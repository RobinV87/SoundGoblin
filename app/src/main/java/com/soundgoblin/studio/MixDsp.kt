package com.soundgoblin.studio
import java.io.*
import kotlin.math.*

data class Fx(val trim:Float=0f,val low:Float=0f,val mid:Float=0f,val high:Float=0f,val threshold:Float=-18f,val ratio:Float=1f,val gate:Float=-80f,val bypass:Boolean=false)
data class MixSource(val file:File,val gain:Float,val pan:Float,val fx:Fx)
object MixDsp {
 private fun amp(db:Float)=10.0.pow(db/20.0)
 private class Processor(val fx:Fx){
  var low=0.0;var upper=0.0;var env=0.0;var reduction=1.0;var gateGain=1.0
  fun process(input:Double):Double{
   if(fx.bypass)return input
   val x=input*amp(fx.trim)
   val target=if(abs(x)<amp(fx.gate))0.0 else 1.0
   gateGain+=(target-gateGain)*if(target>gateGain)0.02 else 0.0004
   val gated=x*gateGain
   low+=0.026*(gated-low);upper+=0.325*(gated-upper)
   val y=low*amp(fx.low)+(upper-low)*amp(fx.mid)+(gated-upper)*amp(fx.high)
   env+=(abs(y)-env)*if(abs(y)>env)0.004 else 0.0002
   val db=20*log10(env.coerceAtLeast(1e-9))
   val wanted=amp((-max(0.0,db-fx.threshold)*(1-1/fx.ratio.coerceAtLeast(1f))).toFloat())
   reduction+=(wanted-reduction)*if(wanted<reduction)0.004 else 0.0002
   return y*reduction
  }
 }
 fun render(sources:List<MixSource>,master:Fx,volume:Float,ceiling:Float,out:File){
  require(sources.isNotEmpty())
  val frames=sources.maxOf{(it.file.length()-44).coerceAtLeast(0)/2}
  require(frames <= (Int.MAX_VALUE-36)/4)
  val inputs=mutableListOf<DataInputStream>()
  try{
   sources.forEach{src->inputs.add(DataInputStream(BufferedInputStream(src.file.inputStream())).also{it.skipBytes(44)})}
   val processors=sources.map{Processor(it.fx)}
   val left=Processor(master);val right=Processor(master)
   DataOutputStream(BufferedOutputStream(out.outputStream())).use{w->
    fun le(v:Int,n:Int){repeat(n){w.writeByte(v shr (8*it))}}
    w.writeBytes("RIFF");le((frames*4+36).toInt(),4);w.writeBytes("WAVEfmt ");le(16,4);le(1,2);le(2,2);le(48000,4);le(192000,4);le(4,2);le(16,2);w.writeBytes("data");le((frames*4).toInt(),4)
    val lengths=sources.map{(it.file.length()-44)/2}
    val cap=amp(ceiling)
    for(frame in 0 until frames){
     var l=0.0;var r=0.0
     sources.forEachIndexed{i,s->
      if(frame<lengths[i]){
       val sample=(inputs[i].readUnsignedByte() or (inputs[i].readUnsignedByte() shl 8)).toShort()/32768.0
       val x=processors[i].process(sample)*s.gain
       l+=x*(1-s.pan.coerceAtLeast(0f));r+=x*(1+s.pan.coerceAtMost(0f))
      }
     }
     l=left.process(l)*volume;r=right.process(r)*volume
     val scale=if(master.bypass)1.0 else min(1.0,cap/max(max(abs(l),abs(r)),1e-9))
     le((l*scale*32767).coerceIn(-32768.0,32767.0).toInt(),2)
     le((r*scale*32767).coerceIn(-32768.0,32767.0).toInt(),2)
    }
   }
  }finally{inputs.forEach{runCatching{it.close()}}}
 }
}
