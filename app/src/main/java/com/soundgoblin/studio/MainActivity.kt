package com.soundgoblin.studio

import android.Manifest
import android.content.pm.PackageManager
import android.media.*
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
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
 private var playing by mutableStateOf(false)
 private var paused by mutableStateOf(false)
 private fun stopPlayback(){players.values.forEach { it.release() };players.clear();playing=false;paused=false}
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
  takes.addAll(filesDir.listFiles()?.filter { it.extension=="wav" }?.sortedByDescending { it.lastModified() } ?: emptyList())
  setContent { MaterialTheme(colorScheme=darkColorScheme(primary=Color(0xFFBD8AFF),secondary=Color(0xFF58E4DF),background=Color(0xFF100D1C),surface=Color(0xFF211A33))) { Studio() } }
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
  Surface(Modifier.fillMaxSize()) {
   BoxWithConstraints(Modifier.fillMaxSize().padding(16.dp)) {
    val wide=maxWidth>=700.dp
    Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
     Text("◈  SoundGoblin",style=MaterialTheme.typography.headlineMedium,color=Color(0xFFBD8AFF))
     Text("STUDIO / LOCAL SESSION     •     "+status,color=Color(0xFF58E4DF))
     Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
      Button(onClick={startRecording()},enabled=!recording){Text("● REC")}
      OutlinedButton(onClick={capture=false;stopPlayback();if(!recording)status="Stopped"}){Text("■ STOP")}
      OutlinedButton(onClick={play()},enabled=takes.isNotEmpty()&&!recording){Text("▶ PLAY")}
      if(playing||paused) OutlinedButton(onClick={togglePause()},enabled=!recording){Text(if(playing)"Ⅱ" else "▶")}
     }
     if(wide) Row(Modifier.weight(1f),horizontalArrangement=Arrangement.spacedBy(12.dp)){
      Column(Modifier.weight(3f)){Timeline()}
      Column(Modifier.weight(1f)){Inspector()}
     } else { Column(Modifier.weight(1f)){Timeline()};Inspector() }
    }
   }
  }
 }
 @Composable private fun Timeline(){
  Text("MULTITRACK / SESSION",color=Color(0xFFBD8AFF))
  LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)){
   items(takes){file ->
    Card(onClick={selected=file},colors=CardDefaults.cardColors(containerColor=if(selected==file)Color(0xFF49316B) else Color(0xFF211A33))){
     Column(Modifier.fillMaxWidth().padding(12.dp)){
      Text(file.nameWithoutExtension)
      var waveform by remember(file){mutableStateOf(emptyList<Float>())}
      LaunchedEffect(file){waveform=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){peaks(file)}}
      Canvas(Modifier.fillMaxWidth().height(52.dp)){
       drawRect(Color(0xFF171126))
       waveform.forEachIndexed { i,v -> val x=(i+.5f)*size.width/waveform.size;val h=v*size.height*.48f
        drawLine(Color(0xFFBD8AFF),Offset(x,size.height/2-h),Offset(x,size.height/2+h),strokeWidth=2f)
       }
      }
      Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
       FilterChip(selected=muted[file]==true,onClick={muted[file]=muted[file]!=true;mix()},label={Text("MUTE")})
       FilterChip(selected=solo==file,onClick={solo=if(solo==file)null else file;mix()},label={Text("SOLO")})
      }
      Text("Volume")
      Slider(value=gains[file]?:0.7f,onValueChange={gains[file]=it;mix()})
      Text("Pan")
      Slider(value=pans[file]?:0f,onValueChange={pans[file]=it;mix()},valueRange=-1f..1f)
      Text("${(file.length()-44).coerceAtLeast(0)/96000} s • PCM 48 kHz mono")
     }
    }
   }
  }
 }
 @Composable private fun Inspector(){
  Row { Checkbox(checked=overdub,onCheckedChange={overdub=it},enabled=!recording);Text("Overdub") }
  Text("INPUT / MASTER",color=Color(0xFFBD8AFF))
  Canvas(Modifier.fillMaxWidth().height(22.dp)){
   drawRect(Color(0xFF302744))
   drawRect(if(level>.95f)Color.Red else Color(0xFF58E4DF),size=androidx.compose.ui.geometry.Size(size.width*level,size.height))
  }
  Text(if(recording)"LIVE INPUT" else "INPUT IDLE")
  OutlinedButton(onClick={selected?.let{export.launch(it.name)}},enabled=selected!=null&&!recording){Text("Export WAV")}
 }
}
