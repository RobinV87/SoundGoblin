package com.soundgoblin.studio

import android.Manifest
import android.content.pm.PackageManager
import android.media.*
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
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
 private var downloading=false
 private fun installUpdate(url:String){
  if(downloading)return
  if(!packageManager.canRequestPackageInstalls()){
   startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,android.net.Uri.parse("package:"+packageName)))
   updateStatus="Allow installs, then tap update";return
  }
  downloading=true;updateStatus="Downloading…"
  thread{
   try{
    val dir=File(cacheDir,"updates").apply{mkdirs()}
    val apk=File(dir,"SoundGoblin.apk")
    val conn=java.net.URL(url).openConnection() as java.net.HttpURLConnection
    conn.connectTimeout=15000;conn.readTimeout=30000
    try{check(conn.responseCode==200);conn.inputStream.use{input->apk.outputStream().use{input.copyTo(it)}}}finally{conn.disconnect()}
    val flags=PackageManager.GET_SIGNING_CERTIFICATES
    @Suppress("DEPRECATION")
    val archive=packageManager.getPackageArchiveInfo(apk.absolutePath,if(android.os.Build.VERSION.SDK_INT>=28)flags else PackageManager.GET_SIGNATURES)?:error("Invalid APK")
    check(archive.packageName==packageName){"Wrong package"}
    @Suppress("DEPRECATION")
    val installed=packageManager.getPackageInfo(packageName,if(android.os.Build.VERSION.SDK_INT>=28)flags else PackageManager.GET_SIGNATURES)
    @Suppress("DEPRECATION")
    val same=if(android.os.Build.VERSION.SDK_INT>=28)archive.signingInfo?.apkContentsSigners?.toSet()==installed.signingInfo?.apkContentsSigners?.toSet() else archive.signatures?.toSet()==installed.signatures?.toSet()
    check(same){"Signing mismatch; keep existing app"}
    @Suppress("DEPRECATION")
    check(archive.versionCode>installed.versionCode){"Not a newer build"}
    runOnUiThread{
     downloading=false;updateStatus="Install update"
     val uri=androidx.core.content.FileProvider.getUriForFile(this,packageName+".updates",apk)
     try{startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive").addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION))}catch(e:Exception){updateStatus="Installer unavailable"}
    }
   }catch(e:Exception){runOnUiThread{downloading=false;updateStatus=e.message?:"Update failed"}}
  }
 }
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
     runOnUiThread {updateUrl=if(newer) (0 until json.getJSONArray("assets").length()).map{json.getJSONArray("assets").getJSONObject(it)}.firstOrNull{it.getString("name")=="SoundGoblin.apk"}?.getString("browser_download_url") else null;updateStatus=if(newer)"Update "+tag else "Up to date"}
    } finally {connection.disconnect()}
   } catch(e:Exception){runOnUiThread{updateStatus="Retry updates"}}
  }
 }
 private val channelFx=mutableStateMapOf<File,Fx>()
 private var masterFx by mutableStateOf(Fx())
 private var ceiling by mutableFloatStateOf(-1f)
 private var rendering by mutableStateOf(false)
 private val mixExport=registerForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")){uri->
  if(uri!=null){val file=File(cacheDir,"master-preview.wav");try{contentResolver.openOutputStream(uri)?.use{out->file.inputStream().use{it.copyTo(out)}};status="Master exported"}catch(e:Exception){status="Export failed"}}
 }
 private fun renderMaster(preview:Boolean){
  if(recording||rendering)return
  val sources=takes.filter{muted[it]!=true&&(solo==null||solo==it)}.map{MixSource(it,gains[it]?:.7f,pans[it]?:0f,channelFx[it]?:Fx())}
  if(sources.isEmpty()){status="No audible channels";return}
  stopPlayback();rendering=true;status="Rendering master"
  val fx=masterFx;val gain=master;val cap=ceiling
  thread{
   val out=File(cacheDir,"master-preview.wav")
   try{MixDsp.render(sources,fx,gain,cap,out);runOnUiThread{
    rendering=false;status="Master ready"
    if(preview){try{val p=MediaPlayer();players[out]=p;p.setDataSource(out.absolutePath);p.prepare();p.setOnCompletionListener{stopPlayback();status="Master ready"};p.start();playing=true;status="Master preview"}catch(e:Exception){stopPlayback();status="Preview failed"}}
    else mixExport.launch("SoundGoblin-master.wav")
   }}catch(e:Exception){runOnUiThread{rendering=false;status="Render failed"}}
  }
 }
 private val drumSteps=mutableStateListOf<Boolean>().apply{repeat(128){i->add(when(i/16){0->i%16 in listOf(0,8);1->i%16 in listOf(4,12);2->i%2==0;else->false})}}
 private val drumVolumes=mutableStateListOf<Float>().apply{repeat(8){add(.8f)}}
 private var drumBpm by mutableStateOf(120)
 private var drumBars by mutableStateOf(4)
 private var drumBusy by mutableStateOf(false)
 private fun renderDrums(add:Boolean){
  if(recording||rendering||drumBusy)return
  val pattern=List(8){v->List(16){s->drumSteps[v*16+s]}}
  val volumes=drumVolumes.toList();val bpm=drumBpm;val bars=drumBars
  stopPlayback();drumBusy=true
  thread{
   try{
    val out=if(add)File(filesDir,"Drums-"+System.currentTimeMillis()+".wav") else File(cacheDir,"drum-preview.wav")
    DrumEngine.render(pattern,volumes,bpm,if(add)bars else 1,out)
    runOnUiThread{
     drumBusy=false
     if(add){takes.add(out);selected=out;status="Drum track added"}
     else if(!recording){try{val p=MediaPlayer();players[out]=p;p.setDataSource(out.absolutePath);p.prepare();p.isLooping=true;p.start();playing=true;status="Drum preview"}catch(e:Exception){stopPlayback();status="Drum preview failed"}}
    }
   }catch(e:Exception){runOnUiThread{drumBusy=false;status="Drum render failed"}}
  }
 }
 private val takes = mutableStateListOf<File>()
 private var recording by mutableStateOf(false)
 private var level by mutableFloatStateOf(0f)
 private var status by mutableStateOf("Ready")
 private var selected by mutableStateOf<File?>(null)
 private val players = mutableMapOf<File,MediaPlayer>()
 private var master by mutableFloatStateOf(1f)
 private val meterCache = mutableStateMapOf<File,List<Float>>()
 private val prefs by lazy { getSharedPreferences("mix",MODE_PRIVATE) }
 private fun saveMix(){val e=prefs.edit().putFloat("master",master);takes.forEach{f->e.putFloat(f.name+"gain",gains[f]?:.7f).putFloat(f.name+"pan",pans[f]?:0f).putBoolean(f.name+"mute",muted[f]==true)};e.apply()}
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
  p.setVolume(master*g*(1f-pan.coerceAtLeast(0f)),master*g*(1f+pan.coerceAtMost(0f)))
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
  master=prefs.getFloat("master",1f);takes.forEach{f->gains[f]=prefs.getFloat(f.name+"gain",.7f);pans[f]=prefs.getFloat(f.name+"pan",0f);muted[f]=prefs.getBoolean(f.name+"mute",false)}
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
 override fun onStop(){saveMix();capture=false;stopPlayback();super.onStop()}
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
      Column {Text(status,color=Color(0xFF58E4DF),style=MaterialTheme.typography.labelMedium);TextButton(onClick={val url=updateUrl;if(url!=null)installUpdate(url) else checkUpdates()},contentPadding=PaddingValues(0.dp)){Text(updateStatus,style=MaterialTheme.typography.labelSmall)}}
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
        listOf("Tracks","Mixer","FX","Drums","Input").forEach { name ->
         TextButton(onClick={tab=name},modifier=Modifier.fillMaxWidth().background(if(tab==name)Color(0xFF48366D) else Color.Transparent,RoundedCornerShape(5.dp))){Text(name,color=Color.White)}
        }
        Text("FX / MIDI",color=Color(0xFF77738C),style=MaterialTheme.typography.labelSmall)
        Text("Coming later",color=Color(0xFF77738C),style=MaterialTheme.typography.labelSmall)
       }
       Column(Modifier.weight(1f)){
        Box(Modifier.weight(1f)){if(tab=="Drums")DrumRack() else if(tab=="FX")FxRack() else if(tab=="Input")Inspector() else if(tab=="Mixer")Mixer() else Timeline()}
        if(tab!="Mixer"&&tab!="FX"&&tab!="Drums") Row(Modifier.height(240.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)){
         Box(Modifier.weight(3f)){Mixer()}
         Box(Modifier.weight(1f)){Inspector()}
        }
       }
      }
     }else{
      Box(Modifier.weight(1f)){
       when(tab){"Drums"->DrumRack();"FX"->FxRack();"Mixer"->Mixer();"Input"->Inspector();else->Timeline()}
      }
      Row(Modifier.fillMaxWidth().height(52.dp).background(Color(0xFF1D1B30),RoundedCornerShape(8.dp)),horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically){
       listOf("Tracks","Mixer","FX","Drums","Input").forEachIndexed { i,name ->
        Column(Modifier.weight(1f).fillMaxHeight().clickable{tab=name},horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){val c=if(tab==name)Color(0xFFBD8AFF) else Color(0xFF9B98B2);Text(listOf("▤","≡","FX","DR","◉")[i],color=c);Text(name,color=c,style=MaterialTheme.typography.labelSmall)}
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
  val palette=listOf(Color(0xFFBD8AFF),Color(0xFF669BFF),Color(0xFF4BE29A),Color(0xFFFF68B1))
  LaunchedEffect(takes.toList()){takes.toList().forEach{f->if(!meterCache.containsKey(f))meterCache[f]=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){peaks(f)}}}
  fun signal(f:File):Float {
   if(!playing || muted[f]==true || (solo!=null&&solo!=f))return 0f
   val p=meterCache[f]?:return 0f
   val ms=(f.length()-44).coerceAtLeast(0)/96f
   if(ms<=0||cursorMs>=ms||p.isEmpty())return 0f
   return p[(cursorMs/ms*p.size).toInt().coerceIn(0,p.lastIndex)]*(gains[f]?:.7f)*master
  }
  Column(Modifier.fillMaxSize().background(Color(0xFF10101C),RoundedCornerShape(8.dp)).padding(4.dp)){
   Row(Modifier.fillMaxWidth().padding(3.dp),horizontalArrangement=Arrangement.SpaceBetween){
    Text("MIX CONSOLE",color=Color(0xFFBD8AFF),style=MaterialTheme.typography.labelMedium)
    Text("PCM PEAK EST.  /  "+takes.size+" CH",color=Color(0xFF9B98B2),style=MaterialTheme.typography.labelSmall)
   }
   Row(Modifier.weight(1f),horizontalArrangement=Arrangement.spacedBy(4.dp)){
    androidx.compose.foundation.lazy.LazyRow(Modifier.weight(1f).fillMaxHeight(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
     items(takes,key={it.name}){f->
      val i=takes.indexOf(f);val tint=palette[i%4]
      ChannelStrip("CH %02d".format(i+1),tint,gains[f]?:.7f,pans[f]?:0f,signal(f),muted[f]==true,solo==f,
       {gains[f]=it;mix();saveMix()},{pans[f]=it;mix();saveMix()},
       {muted[f]=muted[f]!=true;mix();saveMix()},{solo=if(solo==f)null else f;mix()})
     }
    }
    ChannelStrip("MASTER",Color(0xFF58E4DF),master,null,takes.sumOf{signal(it).toDouble()}.toFloat(),false,false,{master=it;mix();saveMix()},null,null,null)
   }
  }
 }
 @Composable private fun ChannelStrip(name:String,tint:Color,gain:Float,pan:Float?,peak:Float,isMuted:Boolean,isSolo:Boolean,onGain:(Float)->Unit,onPan:((Float)->Unit)?,onMute:(()->Unit)?,onSolo:(()->Unit)?){
  val shape=RoundedCornerShape(6.dp)
  val gainAction by rememberUpdatedState(onGain)
  val panAction by rememberUpdatedState(onPan)
  val panValue by rememberUpdatedState(pan?:0f)
  Column(Modifier.width(94.dp).fillMaxHeight().clip(shape).background(Brush.verticalGradient(listOf(Color(0xFF29263D),Color(0xFF151522)))).border(1.dp,Color(0xFF39354E),shape).padding(4.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(3.dp)){
   Box(Modifier.fillMaxWidth().background(tint.copy(alpha=.22f),shape).padding(3.dp),contentAlignment=Alignment.Center){Text(name,color=tint,style=MaterialTheme.typography.labelSmall)}
   if(pan!=null){
    Canvas(Modifier.size(32.dp).pointerInput(name){detectDragGestures{change,drag->change.consume();panAction?.invoke((panValue+drag.x/size.width*2f).coerceIn(-1f,1f))}}){
     drawArc(Color(0xFF49445E),135f,270f,false,style=androidx.compose.ui.graphics.drawscope.Stroke(3f))
     drawArc(tint,135f,135f*(pan+1),false,style=androidx.compose.ui.graphics.drawscope.Stroke(3f))
     drawCircle(Color(0xFF10101C),radius=size.minDimension*.36f)
     val a=(pan*135-90)*Math.PI/180
     drawLine(tint,center,Offset(center.x+kotlin.math.cos(a).toFloat()*size.width*.29f,center.y+kotlin.math.sin(a).toFloat()*size.height*.29f),strokeWidth=3f)
    }
   }else Text("OUTPUT",color=tint,style=MaterialTheme.typography.labelSmall)
   Canvas(Modifier.weight(1f).fillMaxWidth().pointerInput(name){detectDragGestures{change,_->change.consume();val t=(1f-change.position.y/size.height).coerceIn(0f,1f);gainAction(if(t==0f)0f else Math.pow(10.0,(-60+60*t)/20.0).toFloat())}}){
    val x=size.width*.66f
    val normalized=if(gain<=0f)0f else ((20*kotlin.math.log10(gain)+60)/60).coerceIn(0f,1f)
    drawLine(Color(0xFF090910),Offset(x,5f),Offset(x,size.height-5f),strokeWidth=9f)
    repeat(24){i->
     val y=size.height*(1-(i+1)/24f)
     val lit=peak>0f && (20*kotlin.math.log10(peak)+60)/60f>=i/24f
     val c=if(i>=22)Color(0xFFFF496B) else if(i>=18)Color(0xFFFFD35C) else Color(0xFF4BE29A)
     drawRect(if(lit)c else c.copy(alpha=.09f),Offset(4f,y),Size(size.width*.19f,(size.height/24f-1f).coerceAtLeast(.5f)))
    }
    repeat(7){i->val y=size.height*i/6;drawLine(Color(0xFF625C76),Offset(x+12,y),Offset(x+20,y))}
    val y=(size.height*(1-normalized)).coerceIn(0f,size.height)
    drawRoundRect(Brush.verticalGradient(listOf(Color(0xFFD4D0E0),Color(0xFF666178)),startY=y-8,endY=y+8),Offset(x-15,y-8),Size(30f,16f),androidx.compose.ui.geometry.CornerRadius(3f))
    drawLine(tint,Offset(x-12,y),Offset(x+12,y),strokeWidth=2f)
   }
   Text(if(gain==0f)"−∞ dB" else "%.1f dB".format(20*kotlin.math.log10(gain)),color=Color(0xFFE1DDED),style=MaterialTheme.typography.labelSmall)
   if(onMute!=null&&onSolo!=null)Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
    listOf(Triple("M",isMuted,onMute),Triple("S",isSolo,onSolo)).forEach{(label,active,action)->
     Box(Modifier.weight(1f).height(30.dp).background(if(active)tint.copy(alpha=.35f) else Color(0xFF10101C),shape).border(1.dp,if(active)tint else Color(0xFF39354E),shape).clickable(onClick=action),contentAlignment=Alignment.Center){Text(label,color=if(active)tint else Color(0xFFB8B4D1))}
    }
   }
  }
 }
 @Composable private fun DrumRack(){
  val colors=listOf(Color(0xFFBD8AFF),Color(0xFF669BFF),Color(0xFF4BE29A),Color(0xFFFF68B1))
  Column(Modifier.fillMaxSize().background(Color(0xFF171329)).padding(8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
   Text("GOBLIN DRUMS / STEP SEQUENCER",color=Color(0xFFBD8AFF))
   Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
    TextButton(onClick={drumBpm=(drumBpm-5).coerceAtLeast(40)}){Text("−")}
    Text("$drumBpm BPM",color=Color(0xFF58E4DF))
    TextButton(onClick={drumBpm=(drumBpm+5).coerceAtMost(240)}){Text("+")}
    TextButton(onClick={drumSteps.indices.forEach{drumSteps[it]=false}}){Text("Clear")}
   }
   val scroll=androidx.compose.foundation.rememberScrollState()
   Column(Modifier.weight(1f).then(Modifier.horizontalScroll(scroll)).verticalScroll(androidx.compose.foundation.rememberScrollState()),verticalArrangement=Arrangement.spacedBy(4.dp)){
    Row{Spacer(Modifier.width(100.dp));repeat(16){i->Box(Modifier.width(36.dp),contentAlignment=Alignment.Center){Text(if(i%4==0)(i/4+1).toString() else "·",color=Color.Gray)}}}
    DrumEngine.names.forEachIndexed{v,name->
     Row(verticalAlignment=Alignment.CenterVertically){
      Column(Modifier.width(100.dp)){Text(name,color=colors[v%4],style=MaterialTheme.typography.labelMedium);Slider(drumVolumes[v],{drumVolumes[v]=it},modifier=Modifier.height(24.dp))}
      repeat(16){i->
       val on=drumSteps[v*16+i];val tint=colors[v%4]
       val active=playing&&status=="Drum preview"&&((cursorMs*drumBpm/15000)%16).toInt()==i
       Box(Modifier.width(36.dp).height(36.dp).padding(2.dp).clip(RoundedCornerShape(4.dp)).background(if(on)tint else if(i%4==0)Color(0xFF39354E) else Color(0xFF252339)).border(1.dp,if(active)Color.White else tint.copy(alpha=.25f),RoundedCornerShape(4.dp)).clickable{drumSteps[v*16+i]=!on})
      }
     }
    }
   }
   Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
    TextButton(onClick={drumBars=if(drumBars>=16)1 else drumBars*2}){Text("$drumBars bars")}
    Button(onClick={if(playing&&status=="Drum preview"){stopPlayback();status="Ready"}else renderDrums(false)},enabled=!drumBusy&&!recording){Text(if(playing&&status=="Drum preview")"Stop" else "Preview")}
    OutlinedButton(onClick={renderDrums(true)},enabled=!drumBusy&&!recording){Text("Add track")}
   }
  }
 }
 @Composable private fun FxRack(){
  var bus by remember{mutableStateOf(true)}
  val file=selected?.takeIf{it in takes}?:takes.firstOrNull()
  val fx=if(bus)masterFx else channelFx[file]?:Fx()
  fun set(v:Fx){if(bus)masterFx=v else if(file!=null)channelFx[file]=v}
  LazyColumn(Modifier.fillMaxSize().background(Color(0xFF171329)).padding(8.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
   item{
    Text("GOBLIN FX / MASTERING",color=Color(0xFFBD8AFF))
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
     FilterChip(bus,{bus=true},{Text("MASTER")})
     FilterChip(!bus,{bus=false},{Text("CHANNEL")},enabled=takes.isNotEmpty())
    }
    if(!bus)androidx.compose.foundation.lazy.LazyRow(horizontalArrangement=Arrangement.spacedBy(4.dp)){items(takes){f->FilterChip(file==f,{selected=f},{Text("CH "+(takes.indexOf(f)+1))})}}
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){FilterChip(fx.bypass,{set(fx.copy(bypass=!fx.bypass))},{Text("BYPASS")});TextButton(onClick={set(Fx());if(bus)ceiling=-1f}){Text("RESET")}}
   }
   item{FxSlider("INPUT TRIM",fx.trim,-18f..12f){set(fx.copy(trim=it))}}
   item{FxSlider("LOW EQ",fx.low,-12f..12f){set(fx.copy(low=it))}}
   item{FxSlider("MID EQ",fx.mid,-12f..12f){set(fx.copy(mid=it))}}
   item{FxSlider("HIGH EQ",fx.high,-12f..12f){set(fx.copy(high=it))}}
   item{FxSlider("COMP THRESHOLD",fx.threshold,-60f..0f){set(fx.copy(threshold=it))}}
   item{FxSlider("COMP RATIO",fx.ratio,1f..10f," :1"){set(fx.copy(ratio=it))}}
   item{FxSlider("GATE",fx.gate,-80f..-20f){set(fx.copy(gate=it))}}
   if(bus)item{FxSlider("LIMITER CEILING",ceiling,-12f..0f){ceiling=it}}
   item{
    Text("FX applied on rendered preview and stereo export.",color=Color(0xFFB8B4D1))
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
     Button(onClick={renderMaster(true)},enabled=!rendering&&!recording&&takes.isNotEmpty()){Text("Preview FX")}
     OutlinedButton(onClick={renderMaster(false)},enabled=!rendering&&!recording&&takes.isNotEmpty()){Text("Export master")}
    }
   }
  }
 }
 @Composable private fun FxSlider(name:String,value:Float,range:ClosedFloatingPointRange<Float>,unit:String=" dB",change:(Float)->Unit){
  Column(Modifier.fillMaxWidth().background(Color(0xFF222039),RoundedCornerShape(6.dp)).padding(horizontal=8.dp)){
   Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text(name,color=Color(0xFFBD8AFF),style=MaterialTheme.typography.labelMedium);Text("%.1f".format(value)+unit,color=Color(0xFF58E4DF))}
   Slider(value,change,valueRange=range)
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
