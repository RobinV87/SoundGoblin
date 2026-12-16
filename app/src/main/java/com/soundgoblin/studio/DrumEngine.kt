package com.soundgoblin.studio
import java.io.*
import kotlin.math.*
import kotlin.random.Random

object DrumEngine {
 val names=listOf("Kick","Snare","Closed hat","Open hat","Low tom","High tom","Clap","Ride")
 fun render(pattern:List<List<Boolean>>,volumes:List<Float>,bpm:Int,bars:Int,out:File){
  val rate=48000
  val step=(rate*60.0/bpm/4).roundToInt()
  val frames=step*16*bars
  val mix=FloatArray(frames)
  val random=Random(42)
  for(bar in 0 until bars)for(s in 0 until 16)for(v in names.indices){
   if(!pattern[v][s])continue
   val start=(bar*16+s)*step
   val duration=listOf(.32,.20,.065,.35,.30,.23,.17,.48)[v]
   var phase=0.0;var previous=0.0
   for(i in 0 until min((duration*rate).toInt(),frames-start)){
    val t=i.toDouble()/rate
    val noise=random.nextDouble(-1.0,1.0)
    val bright=noise-previous;previous=noise
    val freq=when(v){0->48+110*exp(-t*45);4->95+80*exp(-t*25);5->160+90*exp(-t*30);else->180.0}
    phase+=2*PI*freq/rate
    val x=when(v){
     0->sin(phase)*exp(-t*13)
     1->(.7*noise+.3*sin(phase))*exp(-t*24)
     2->bright*.45*exp(-t*75)
     3->bright*.38*exp(-t*14)
     4,5->sin(phase)*exp(-t*16)
     6->noise*exp(-t*25)*(.4+.6*abs(sin(t*PI*75)))
     else->(.3*bright+.2*sin(2*PI*3170*t)+.2*sin(2*PI*4871*t))*exp(-t*8)
    }
    mix[start+i]+=(x*volumes[v]*.55).toFloat()
   }
  }
  DataOutputStream(BufferedOutputStream(out.outputStream())).use{w->
   fun le(v:Int,n:Int){repeat(n){w.writeByte(v shr (8*it))}}
   w.writeBytes("RIFF");le(frames*2+36,4);w.writeBytes("WAVEfmt ");le(16,4);le(1,2);le(1,2);le(rate,4);le(rate*2,4);le(2,2);le(16,2);w.writeBytes("data");le(frames*2,4)
   mix.forEach{le((tanh(it.toDouble())*32767).toInt(),2)}
  }
 }
}
