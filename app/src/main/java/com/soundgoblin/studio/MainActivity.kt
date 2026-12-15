package com.soundgoblin.studio

import android.Manifest
import android.content.pm.PackageManager
import android.media.*
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {
 private var updateUrl by mutableStateOf<String?>(null)
 private var updateStatus by mutableStateOf("Check updates")
 private fun checkUpdates(){
  updateStatus="Checking…"
  thread {
   try {
    val connection=java.net.URL("https://api.github.com/repos/RobinV87/SoundGoblin/releases/latest").openConnection() as java.net.HttpURLConnection
    connection.connectTimeout=10000;connection.readTimeout=10000
    try {
     if(connection.responseCode==404){runOnUiThread{updateStatus="No release yet"};return@thread}
     val json=org.json.JSONObject(connection.inputStream.bufferedReader().use{it.readText()})
     val tag=json.getString("tag_name")
     val installed=packageManager.getPackageInfo(packageName,0).versionName.orEmpty()
     fun version(v:String)=v.removePrefix("v").substringBefore("-").split(".").map{it.toIntOrNull()?:0}
     val a=version(tag);val b=version(installed)
     val newer=(0 until maxOf(a.size,b.size)).map{(a.getOrNull(it)?:0).compareTo(b.getOrNull(it)?:0)}.firstOrNull{it!=0}==1
     runOnUiThread {updateUrl=if(newer)json.getString("html_url") else null;updateStatus=if(newer)"Update "+tag else "Up to date"}
    } finally {connection.disconnect()}
   } catch(e:Exception){runOnUiThread{updateStatus="Retry updates"}}
  }
 }
 private val takes = mutableStateListOf<File>()
 private var recording by mutableStateOf(false)
 private var level by mutableFloatStateOf(0f)
 private var status by mutableStateOf("Ready")
 private var selected by mutableStateOf<File?>(null)
 private val players = mutableMapOf<File,MediaPlayer>()
 private val gains = mutableStateMapOf<File,Float>()
 private val pans = mutableStateMapOf<File,Float>()
 private val muted = mutableStateMapOf<File,Boolean>()
 private var solo by mutableStateOf<File?>(null)
 private var overdub by mutableStateOf(false)
 private var cursorMs by mutableStateOf(0L)
 private var playing by mutableStateOf(false)
 private var paused by mutableStateOf(false)
 private fun stopPlayback(){players.values.forEach { it.release() };players.clear();playing=false;paused=false;cursorMs=0L}
 private fun mix(){players.forEach { (file,p) ->
  val g=if(muted[file]==true || (solo!=null && solo!=file)) 0f else gains[file]?:0.7f
  val pan=pans[file]?:0f
  p.setVolume(g*(1f-pan.coerceAtLeast(0f)),g*(1f+pan.coerceAtMost(0f)))
 }}
 private fun startMix(){
  stopPlayback()
  try {
   takes.forEach { file -> val p=MediaPlayer();players[file]=p;p.setDataSource(file.absolutePath);p.prepare()
    p.setOnCompletionListener { if(players.values.none { it.isPlaying }) {playing=false;paused=false;if(!recording)status="Ready"} }
   }
   mix();players.values.forEach { it.start() };playing=players.isNotEmpty()
  } catch(e:Exception){stopPlayback();status="Playback failed"}
 }
 private fun togglePause(){
  if(playing){players.values.forEach { if(it.isPlaying)it.pause() };playing=false;paused=true}
  else if(paused){players.values.forEach { if(it.currentPosition<it.duration)it.start() };playing=true;paused=false}
 }
 private fun peaks(file:File):List<Float> = try {
  RandomAccessFile(file,"r").use { input ->
   val count=((input.length()-44)/2).coerceAtLeast(0)
   List(160){ bin ->
    val start=count*bin/160;val end=count*(bin+1)/160
    var peak=0;var pos=start
    val stride=((end-start)/256).coerceAtLeast(1)
    while(pos<end){input.seek(44+pos*2);val lo=input.read();val hi=input.read();if(lo<0||hi<0)break
     peak=maxOf(peak,abs(((hi shl 8) or lo).toShort().toInt()));pos+=stride}
    peak/32768f
   }
  }
 } catch(e:Exception){emptyList()}

 @Volatile private var capture = false
 private var worker: Thread? = null
 private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { if(it) startRecording() else status="Microphone permission denied" }
 private val export = registerForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) { uri ->
   val file=selected
   if(uri!=null && file!=null) try { contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }; status="Exported" } catch(e:Exception){status="Export failed"}
 }
 override fun onCreate(savedInstanceState:Bundle?) {
  super.onCreate(savedInstanceState)
  checkUpdates()
  takes.addAll(filesDir.listFiles()?.filter { it.extension=="wav" }?.sortedByDescending { it.lastModified() } ?: emptyList())
  setContent { MaterialTheme(colorScheme=darkColorScheme(primary=Color(0xFFBD8AFF),secondary=Color(0xFF58E4DF),background=Color(0xFF090815),surface=Color(0xFF171329))) { Studio() } }
 }
 private fun startRecording(){
  if(recording || worker?.isAlive==true)return
  if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){permission.launch(Manifest.permission.RECORD_AUDIO);return}
  stopPlayback()
  capture=true;recording=true;status="Recording"
  if(overdub)startMix()
  worker=thread {
   val rate=48000
   val temp=File(filesDir,"Take-${System.currentTimeMillis()}.part")
   var recorder:AudioRecord?=null
   try {
    val size=AudioRecord.getMinBufferSize(rate,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
    require(size>0)
    val input=AudioRecord(MediaRecorder.AudioSource.MIC,rate,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,size*2)
    recorder=input
    require(input.state==AudioRecord.STATE_INITIALIZED)
    input.startRecording()
    RandomAccessFile(temp,"rw").use { out ->
     out.write(ByteArray(44))
     val buffer=ShortArray(size/2)
     while(capture){
      val n=input.read(buffer,0,buffer.size)
      if(n<0) error("Audio read failed")
      var peak=0
      for(i in 0 until n){val v=buffer[i].toInt();out.write(v and 255);out.write((v shr 8) and 255);peak=maxOf(peak,abs(v))}
      val meter=peak/32768f
      runOnUiThread { level=meter }
     }
     val bytes=(out.length()-44).toInt()
     out.seek(0)
     fun le(v:Int,n:Int){repeat(n){out.write((v shr (it*8)) and 255)}}
     out.writeBytes("RIFF");le(bytes+36,4);out.writeBytes("WAVEfmt ");le(16,4);le(1,2);le(1,2);le(rate,4);le(rate*2,4);le(2,2);le(16,2);out.writeBytes("data");le(bytes,4)
    }
    val final=File(filesDir,temp.nameWithoutExtension+".wav")
    check(temp.renameTo(final))
    runOnUiThread { takes.add(0,final);selected=final;status="Take saved" }
   } catch(e:Exception){runOnUiThread { status="Recording failed: "+(e.message?:"unknown") }}
   finally { try{recorder?.stop()}catch(_:Exception){};recorder?.release();capture=false;runOnUiThread { recording=false;level=0f;stopPlayback() } }
  }
 }
 private fun play(){if(!recording){startMix();if(playing)status="Playing"}}
 override fun onStop(){capture=false;stopPlayback();super.onStop()}
 @Composable private fun Studio(){
  var tab by remember { mutableStateOf("Tracks") }
  Surface(Modifier.fillMaxSize(),color=Color(0xFF090615)) {
   BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF10101C)).systemBarsPadding().padding(horizontal=12.dp,vertical=6.dp)) {
    val wide=maxWidth>=700.dp
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
     Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
      Row(horizontalArrangement=Arrangement.spacedBy(7.dp)){
       Canvas(Modifier.size(34.dp)){
        val w=size.width;val h=size.height;val p=androidx.compose.ui.graphics.Path().apply{moveTo(w*.08f,h*.23f);lineTo(w*.34f,h*.38f);lineTo(w*.5f,h*.22f);lineTo(w*.66f,h*.38f);lineTo(w*.92f,h*.23f);lineTo(w*.77f,h*.69f);lineTo(w*.5f,h*.91f);lineTo(w*.23f,h*.69f);close()}
        drawPath(p,Color(0xFFB36BFF))
        drawLine(Color(0xFF090815),Offset(w*.29f,h*.47f),Offset(w*.44f,h*.55f),strokeWidth=4f)
        drawLine(Color(0xFF090815),Offset(w*.71f,h*.47f),Offset(w*.56f,h*.55f),strokeWidth=4f)
        drawArc(Color(0xFF58E4DF),180f,180f,false,topLeft=Offset(w*.13f,h*.02f),size=androidx.compose.ui.geometry.Size(w*.74f,h*.72f),style=androidx.compose.ui.graphics.drawscope.Stroke(2.5f))
       }
       Column {Text("SoundGoblin",style=MaterialTheme.typography.titleMedium,color=Color(0xFFF7D9FF));Text("SESSION 001  /  LOCAL",style=MaterialTheme.typography.labelSmall,color=Color(0xFF58E4DF))}
      }
      Column {Text(status,color=Color(0xFF58E4DF),style=MaterialTheme.typography.labelMedium);TextButton(onClick={val url=updateUrl;if(url!=null)startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse(url))) else checkUpdates()},contentPadding=PaddingValues(0.dp)){Text(updateStatus,style=MaterialTheme.typography.labelSmall)}}
     }
     var elapsed by remember { mutableStateOf(0L) }
     LaunchedEffect(recording,playing,paused){
      if(recording)elapsed=0
      while(recording||playing){
       if(recording)elapsed+=50 else elapsed=players.values.maxOfOrNull{runCatching{it.currentPosition.toLong()}.getOrDefault(0L)}?:0L
       cursorMs=elapsed
       kotlinx.coroutines.delay(50)
      }
     }
     Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Brush.horizontalGradient(listOf(Color(0xFF32174C),Color(0xFF12182E)))).border(1.dp,Color(0xFF7543A3),RoundedCornerShape(16.dp)).padding(8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
      Column(Modifier.weight(1f)){
       Text("%02d:%02d.%03d".format(elapsed/60000,elapsed/1000%60,elapsed%1000),color=Color(0xFF65F4FF),style=MaterialTheme.typography.titleLarge)
       Text(if(recording)"● LIVE CAPTURE" else "STUDIO TRANSPORT",color=Color(0xFFFF63BC),style=MaterialTheme.typography.labelSmall)
      }
      NeonKey("■",Color(0xFFB084FF),true){capture=false;stopPlayback();if(!recording)status="Stopped"}
      NeonKey(if(playing)"Ⅱ" else "▶",Color(0xFF65F4FF),takes.isNotEmpty()&&!recording){if(playing||paused)togglePause()else play()}
      NeonKey("●",Color(0xFFFF428F),!recording){startRecording()}
      FilterChip(selected=overdub,onClick={overdub=!overdub},enabled=!recording,label={Text("DUB")})
     }
     if(wide){
      Row(Modifier.weight(1f),horizontalArrangement=Arrangement.spacedBy(6.dp)){
       Column(Modifier.width(112.dp).fillMaxHeight().background(Color(0xFF1D1B30),RoundedCornerShape(8.dp)).padding(6.dp)){
        Text("SESSION 001",color=Color(0xFFB8B4D1),style=MaterialTheme.typography.labelSmall)
        listOf("Tracks","Mixer","Input").forEach { name ->
         TextButton(onClick={tab=name},modifier=Modifier.fillMaxWidth().background(if(tab==name)Color(0xFF48366D) else Color.Transparent,RoundedCornerShape(5.dp))){Text(name,color=Color.White)}
        }
        Text("FX / MIDI",color=Color(0xFF77738C),style=MaterialTheme.typography.labelSmall)
        Text("Coming later",color=Color(0xFF77738C),style=MaterialTheme.typography.labelSmall)
       }
       Column(Modifier.weight(1f)){
        Box(Modifier.weight(1f)){if(tab=="Input")Inspector() else if(tab=="Mixer")Mixer() else Timeline()}
        Row(Modifier.height(200.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)){
         Box(Modifier.weight(3f)){Mixer()}
         Box(Modifier.weight(1f)){Inspector()}
        }
       }
      }
     }else{
      Box(Modifier.weight(1f)){
       when(tab){"Mixer"->Mixer();"Input"->Inspector();else->Timeline()}
      }
      Row(Modifier.fillMaxWidth().height(52.dp).background(Color(0xFF1D1B30),RoundedCornerShape(8.dp)),horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically){
       listOf("Tracks","Mixer","Input").forEachIndexed { i,name ->
        Column(Modifier.weight(1f).fillMaxHeight().clickable{tab=name},horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){val c=if(tab==name)Color(0xFFBD8AFF) else Color(0xFF9B98B2);Text(listOf("▤","≡","◉")[i],color=c);Text(name,color=c,style=MaterialTheme.typography.labelSmall)}
       }
      }
     }
    }
   }
  }
 }
 @Composable private fun NeonKey(label:String,tint:Color,enabled:Boolean,action:()->Unit){
  Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(Brush.verticalGradient(listOf(tint.copy(alpha=.25f),Color(0xFF100B20)))).border(1.dp,tint.copy(alpha=if(enabled).9f else .25f),RoundedCornerShape(12.dp)).clickable(enabled=enabled,onClick=action),contentAlignment=Alignment.Center){
   Text(label,color=tint.copy(alpha=if(enabled)1f else .35f),style=MaterialTheme.typography.titleLarge)
  }
 }
 @Composable private fun Timeline(){
  val colors=listOf(Color(0xFFBD8AFF),Color(0xFF669BFF),Color(0xFF4BE29A),Color(0xFFFF68B1))
  val duration=(takes.maxOfOrNull{(it.length()-44).coerceAtLeast(0)/96000f}?:1f).coerceAtLeast(1f)
  Column {
   Row(Modifier.fillMaxWidth().background(Color(0xFF171329)).padding(8.dp)){
    Text("TRACK",Modifier.width(88.dp),color=Color(0xFFB8B4D1),style=MaterialTheme.typography.labelSmall)
    Row(Modifier.weight(1f),horizontalArrangement=Arrangement.SpaceBetween){
     repeat(5){Text("%.1fs".format(duration*it/4),color=Color(0xFFB8B4D1),style=MaterialTheme.typography.labelSmall)}
    }
   }
   if(takes.isEmpty()) Box(Modifier.fillMaxWidth().height(150.dp).border(1.dp,Color(0xFF7543A3),RoundedCornerShape(16.dp)),contentAlignment=Alignment.Center){Column(horizontalAlignment=Alignment.CenterHorizontally){Text("YOUR FIRST TAKE",color=Color(0xFFFF58C8));Text("Tap record to capture a riff.",color=Color(0xFFB084FF))}}
   LazyColumn(Modifier.fillMaxSize().background(Color(0xFF121222)),verticalArrangement=Arrangement.spacedBy(3.dp)){
    items(takes){file ->
     val index=takes.indexOf(file)
     val tint=colors[index%colors.size]
     var waveform by remember(file){mutableStateOf(emptyList<Float>())}
     LaunchedEffect(file){waveform=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){peaks(file)}}
     Surface(onClick={selected=file},color=if(selected==file)Color(0xFF302344) else Color(0xFF171329),shape=MaterialTheme.shapes.small){
      Row(Modifier.fillMaxWidth().height(64.dp).padding(3.dp)){
       Column(Modifier.width(88.dp)){
        Text("♫ Track "+(index+1),color=tint,style=MaterialTheme.typography.labelMedium)
        Row{
         TextButton(onClick={muted[file]=muted[file]!=true;mix()},modifier=Modifier.width(40.dp),contentPadding=PaddingValues(0.dp)){Text("M",color=if(muted[file]==true)tint else Color.Gray)}
         TextButton(onClick={solo=if(solo==file)null else file;mix()},modifier=Modifier.width(40.dp),contentPadding=PaddingValues(0.dp)){Text("S",color=if(solo==file)tint else Color.Gray)}
        }
       }
       Canvas(Modifier.weight(1f).fillMaxHeight()){
        val fraction=((file.length()-44).coerceAtLeast(0)/96000f/duration).coerceIn(0f,1f)
        drawRect(Color(0xFF171126))
        repeat(5){val x=size.width*it/4;drawLine(Color.White.copy(alpha=.09f),Offset(x,0f),Offset(x,size.height))}
        drawRect(Brush.verticalGradient(listOf(tint.copy(alpha=.32f),tint.copy(alpha=.08f),tint.copy(alpha=.24f))),size=Size(size.width*fraction,size.height))
        waveform.forEachIndexed { i,v -> val x=(i+.5f)*size.width*fraction/waveform.size;val h=v*size.height*.48f
         drawLine(tint.copy(alpha=.22f),Offset(x,size.height/2-h),Offset(x,size.height/2+h),strokeWidth=3f);drawLine(tint,Offset(x,size.height/2-h),Offset(x,size.height/2+h),strokeWidth=2f)
        }
        val cursor=(cursorMs/1000f/duration).coerceIn(0f,1f)*size.width
        drawLine(Color(0xFFF5E9FF),Offset(cursor,0f),Offset(cursor,size.height),strokeWidth=1.5f)
       }
      }
     }
    }
   }
  }
 }
 @Composable private fun Mixer(){
  Column {
   Text("MIXING DESK",color=Color(0xFFBD8AFF),style=MaterialTheme.typography.labelMedium)
   androidx.compose.foundation.lazy.LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
    items(takes){file ->
     Surface(color=Color(0xFF171329),shape=MaterialTheme.shapes.small){
      Column(Modifier.width(104.dp).padding(5.dp),horizontalAlignment=Alignment.CenterHorizontally){
       Text("Track "+(takes.indexOf(file)+1),color=Color(0xFFBD8AFF))
       Text("%.1f dB".format(20*kotlin.math.log10((gains[file]?:.7f).coerceAtLeast(.0001f).toDouble())),color=Color(0xFFB8B4D1),style=MaterialTheme.typography.labelSmall)
       val tint=listOf(Color(0xFFBD8AFF),Color(0xFF669BFF),Color(0xFF4BE29A),Color(0xFFFF68B1))[takes.indexOf(file)%4]
       val currentGain=gains[file]?:.7f
       Canvas(Modifier.fillMaxWidth().height(72.dp).pointerInput(file){detectDragGestures{change,_->change.consume();gains[file]=(1f-change.position.y/size.height).coerceIn(0f,1f);mix()}}){
        val x=size.width*.5f
        drawLine(Color(0xFF38254F),Offset(x,8f),Offset(x,size.height-8f),strokeWidth=12f)
        drawLine(tint.copy(alpha=.25f),Offset(x,size.height*(1-currentGain)),Offset(x,size.height),strokeWidth=14f)
        drawLine(tint,Offset(x,size.height*(1-currentGain)),Offset(x,size.height),strokeWidth=4f)
        repeat(9){val y=size.height*it/8;drawLine(tint.copy(alpha=.35f),Offset(x+16,y),Offset(x+25,y))}
        val y=(size.height*(1-currentGain)).coerceIn(8f,size.height-8f)
        drawRoundRect(tint.copy(alpha=.25f),Offset(x-26,y-10),Size(52f,20f),androidx.compose.ui.geometry.CornerRadius(5f))
        drawRoundRect(tint,Offset(x-20,y-5),Size(40f,10f),androidx.compose.ui.geometry.CornerRadius(3f))
       }
       val pan=pans[file]?:0f
       Canvas(Modifier.size(38.dp).pointerInput(file){detectDragGestures{change,drag->change.consume();pans[file]=((pans[file]?:0f)+drag.x/size.width*2f).coerceIn(-1f,1f);mix()}}){
        drawCircle(Color(0xFF37334E));drawCircle(Color(0xFF151424),radius=size.minDimension*.39f)
        val a=(pan*135-90)*Math.PI/180
        drawLine(tint,center,Offset(center.x+kotlin.math.cos(a).toFloat()*size.width*.33f,center.y+kotlin.math.sin(a).toFloat()*size.height*.33f),strokeWidth=3f)
       }
       Text(if(pan==0f)"PAN C" else "PAN "+(if(pan<0)"L" else "R")+kotlin.math.abs((pan*100).toInt()),color=Color(0xFFB8B4D1),style=MaterialTheme.typography.labelSmall)
       Row { TextButton(modifier=Modifier.width(44.dp),contentPadding=PaddingValues(0.dp),onClick={muted[file]=muted[file]!=true;mix()}){Text(if(muted[file]==true)"M ✓" else "M")};TextButton(modifier=Modifier.width(44.dp),contentPadding=PaddingValues(0.dp),onClick={solo=if(solo==file)null else file;mix()}){Text(if(solo==file)"S ✓" else "S")} }
      }
     }
    }
   }
  }
 }
 @Composable private fun Inspector(){
  Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
   Text("INPUT / MASTER",color=Color(0xFFBD8AFF))
   Canvas(Modifier.fillMaxWidth().height(12.dp)){
    drawRect(Color(0xFF302744))
    drawRect(if(level>.95f)Color.Red else Color(0xFF58E4DF),size=androidx.compose.ui.geometry.Size(size.width*level,size.height))
   }
   Text(if(recording)"LIVE INPUT" else "INPUT IDLE")
   OutlinedButton(onClick={selected?.let{export.launch(it.name)}},enabled=selected!=null&&!recording){Text("Export WAV")}
  }
 }
}
