package pt.mafarricos.luzcerta.data.omie
import android.content.Context
import kotlinx.coroutines.*
import okhttp3.*
import pt.mafarricos.luzcerta.domain.model.OmieSnapshot
import java.io.File
import java.time.*
import java.time.format.DateTimeFormatter
object OmieParser{
 fun parse(text:String):List<Double>{
  val rows=text.lineSequence().map{it.trim()}.filter{it.isNotEmpty()&&!it.startsWith("MARGINALPDBC",true)&&it!="*"}
   .map{it.split(';')}.filter{it.size>=5&&it[3].trim().toIntOrNull()!=null}.toList()
  require(rows.isNotEmpty()){"OMIE sem linhas"}
  // marginalpdbcpt: ano;mes;dia;periodo;preço PT (€/MWh);
  return rows.sortedBy{it[3].trim().toInt()}.map{it[4].trim().replace(',','.').toDouble()}
 }
}

/**
 * A recolha OMIE começa sempre em ontem (offset 1), por isso uma cache
 * cujo último dia é ontem já é tão fresca como uma recolha nova: reusar
 * evita 30 pedidos sequenciais a cada comparação no mesmo dia.
 */
object OmieCachePolicy{
 fun isFresh(lastDate:String,today:LocalDate):Boolean{
  val last=runCatching{LocalDate.parse(lastDate)}.getOrNull()?:return false
  return !last.isBefore(today.minusDays(1))
 }
}

class OmieRepository(private val context:Context,private val client:OkHttpClient=OkHttpClient.Builder().connectTimeout(10,java.util.concurrent.TimeUnit.SECONDS).readTimeout(20,java.util.concurrent.TimeUnit.SECONDS).build()){
 private val cache=File(context.filesDir,"omie-cache.txt")
 private fun cached():OmieSnapshot?=runCatching{
  if(!cache.exists())return@runCatching null
  val p=cache.readLines()
  OmieSnapshot(p[0].toDouble(),p.drop(4).map{it.toDouble()},p[1],p[2],p[3].toInt(),"cache OMIE")
 }.getOrNull()
 suspend fun recent(days:Int=30):OmieSnapshot?=withContext(Dispatchers.IO){
  val today=LocalDate.now(ZoneId.of("Europe/Lisbon"))
  cached()?.takeIf{it.days>=1&&OmieCachePolicy.isFresh(it.lastDate,today)}
   ?.let{return@withContext it}
  val fmt=DateTimeFormatter.BASIC_ISO_DATE;val all=mutableListOf<Double>();var latest:List<Double> = emptyList()
  var first:LocalDate?=null;var last:LocalDate?=null;var count=0
  for(offset in 1..days+3){
   if(count>=days)break
   val date=today.minusDays(offset.toLong())
   val name="marginalpdbcpt_${date.format(fmt)}.1"
   val url="https://www.omie.es/en/file-download?parents=marginalpdbcpt&filename=$name"
   runCatching{
    client.newCall(Request.Builder().url(url).build()).execute().use{r->
     if(r.isSuccessful){val prices=OmieParser.parse(r.body?.string()?:"");all+=prices;if(latest.isEmpty())latest=prices;first=date;last=last?:date;count++}}
   }
  }
  if(all.isEmpty())return@withContext cached()
  val snap=OmieSnapshot(all.average(),latest,first.toString(),last.toString(),count,"https://www.omie.es/en/file-access-list?parents=/Day-ahead%20Market/1.%20Prices&dir=%20Day-ahead%20market%20hourly%20price%20in%20Portugal&realdir=marginalpdbcpt")
  // Cache é só fallback/reuso: falhar a gravar nunca perde o snapshot obtido.
  runCatching{cache.writeText(listOf(snap.averageEurMwh.toString(),snap.firstDate,snap.lastDate,snap.days.toString()).joinToString("\n")+"\n"+snap.quarterHourlyEurMwh.joinToString("\n"))}
  snap
 }
}
