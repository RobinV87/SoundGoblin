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
 private var player: MediaPlayer? = null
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
  player?.release();player=null
  capture=true;recording=true;status="Recording"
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
   finally { try{recorder?.stop()}catch(_:Exception){};recorder?.release();capture=false;runOnUiThread { recording=false;level=0f } }
  }
 }
 private fun play(){val f=selected?:return; if(recording)return
  try { player?.release();player=MediaPlayer().apply { setDataSource(f.absolutePath);prepare();setOnCompletionListener { status="Ready" };start() };status="Playing" } catch(e:Exception){status="Playback failed"}
 }
 override fun onStop(){capture=false;player?.release();player=null;super.onStop()}
 @Composable private fun Studio(){
  Surface(Modifier.fillMaxSize()) {
   BoxWithConstraints(Modifier.fillMaxSize().padding(16.dp)) {
    val wide=maxWidth>=700.dp
    Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
     Text("◈  SoundGoblin",style=MaterialTheme.typography.headlineMedium,color=Color(0xFFBD8AFF))
     Text("STUDIO / LOCAL SESSION     •     "+status,color=Color(0xFF58E4DF))
     Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
      Button(onClick={startRecording()},enabled=!recording){Text("● REC")}
      OutlinedButton(onClick={capture=false;player?.release();player=null;if(!recording)status="Stopped"}){Text("■ STOP")}
      OutlinedButton(onClick={play()},enabled=selected!=null&&!recording){Text("▶ PLAY")}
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
  Text("TAKES",color=Color(0xFFBD8AFF))
  LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)){
   items(takes){file ->
    Card(onClick={selected=file},colors=CardDefaults.cardColors(containerColor=if(selected==file)Color(0xFF49316B) else Color(0xFF211A33))){
     Column(Modifier.fillMaxWidth().padding(12.dp)){
      Text(file.nameWithoutExtension)
      Text("${(file.length()-44).coerceAtLeast(0)/96000} s • PCM 48 kHz mono")
     }
    }
   }
  }
 }
 @Composable private fun Inspector(){
  Text("INPUT / MASTER",color=Color(0xFFBD8AFF))
  Canvas(Modifier.fillMaxWidth().height(22.dp)){
   drawRect(Color(0xFF302744))
   drawRect(if(level>.95f)Color.Red else Color(0xFF58E4DF),size=androidx.compose.ui.geometry.Size(size.width*level,size.height))
  }
  Text(if(recording)"LIVE INPUT" else "INPUT IDLE")
  OutlinedButton(onClick={selected?.let{export.launch(it.name)}},enabled=selected!=null&&!recording){Text("Export WAV")}
 }
}
