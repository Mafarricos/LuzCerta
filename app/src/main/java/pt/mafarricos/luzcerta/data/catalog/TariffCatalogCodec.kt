package pt.mafarricos.luzcerta.data.catalog
import pt.mafarricos.luzcerta.domain.model.*
/** Codec JSON schema v1 sem dependências (testável em JVM). */
object TariffCatalogCodec {
 fun decode(text:String):TariffCatalog{
  val r=JsonParser(text).parse() as Map<*,*>
  fun Map<*,*>.s(k:String)=this[k]?.toString()?:""
  fun Map<*,*>.d(k:String,def:Double=0.0)=(this[k] as? Number)?.toDouble()?:def
  fun Map<*,*>.i(k:String,def:Int=0)=(this[k] as? Number)?.toInt()?:def
  fun Map<*,*>.b(k:String)=this[k] as? Boolean?:false
  fun prov(m:Map<*,*>?)=Provenance(m?.s("sourceName")?:"",m?.s("sourceUrl")?:"",m?.s("updatedAt")?:"",m?.s("retrievedAt")?:"",m?.s("note")?:"")
  val offers=(r["offers"] as? List<*>?:emptyList<Any>()).map{raw->
   val o=raw as Map<*,*>
   fun list(k:String)=(o[k] as? List<*>?:emptyList<Any>()).map{it as Map<*,*>}
   val idx=(o["indexed"] as? Map<*,*>)?.let{f->IndexedFormula(f.d("alpha",1.0),f.d("adderEurKwh"),f.d("lossesPercent"),
     f.d("tarVazioEurKwh"),f.d("tarForaVazioEurKwh"),f.d("regulationEurKwh"),f.d("socialTariffFinancingEurKwh"),
     (f["omieReferenceEurMwh"] as? Number)?.toDouble(),f.s("formulaText"))}
   CatalogOffer(o.s("id"),o.s("supplier"),o.s("name"),
    runCatching{TariffType.valueOf(o.s("type"))}.getOrElse{error("type inválido ${o.s("type")}")},
    o.d("powerKva"),runCatching{CountingCycle.valueOf(o.s("cycle"))}.getOrElse{error("cycle inválido")},
    o.d("fixedTermPerDay"),o.d("priceVazio"),o.d("priceForaVazio"),o.s("supplyType").ifBlank{"ELE"},
    o.s("modality"),o.s("contractDuration"),o.d("annualServiceCostEur"),
    list("conditions").map{ConditionKind.valueOf(it.s("kind")) to it.s("description")}.map{OfferCondition(it.first,it.second)},
    list("promotions").map{Promotion(it.s("description"),(it["months"] as? Number)?.toInt(),it.d("monthlyDiscountEur"),it.d("energyDiscountPercent"),it.d("fixedDiscountPercent"),it.d("oneOffCreditEur"))},
    list("packs").map{ServicePack(it.s("name"),it.d("monthlyCostEur"),it.b("mandatory"),it.s("description"))},
    list("discounts").map{OfferDiscount(it.s("description"),it.d("monthlyEur"),(it["months"] as? Number)?.toInt(),it.d("oneOffEur"),it.b("requiresCode"))},
    idx,o.s("validFrom"),o.s("validTo"),prov(o["provenance"] as? Map<*,*>))
  }
  return TariffCatalog(r.i("schemaVersion"),r.s("catalogVersion"),r.s("generatedAt"),prov(r["provenance"] as? Map<*,*>),offers)
 }
 fun encode(c:TariffCatalog):String{
  fun q(s:String)="\""+s.replace("\\","\\\\").replace("\"","\\\"").replace("\n","\\n")+"\""
  fun p(x:Provenance)="{\"sourceName\":${q(x.sourceName)},\"sourceUrl\":${q(x.sourceUrl)},\"updatedAt\":${q(x.updatedAt)},\"retrievedAt\":${q(x.retrievedAt)},\"note\":${q(x.note)}}"
  val offers=c.offers.joinToString(","){o->
   val idx=o.indexed?.let{f->",\"indexed\":{\"alpha\":${f.alpha},\"adderEurKwh\":${f.adderEurKwh},\"lossesPercent\":${f.lossesPercent},\"tarVazioEurKwh\":${f.tarVazioEurKwh},\"tarForaVazioEurKwh\":${f.tarForaVazioEurKwh},\"regulationEurKwh\":${f.regulationEurKwh},\"socialTariffFinancingEurKwh\":${f.socialTariffFinancingEurKwh},\"omieReferenceEurMwh\":${f.omieReferenceEurMwh},\"formulaText\":${q(f.formulaText)}}" }?:""
   "{\"id\":${q(o.id)},\"supplier\":${q(o.supplier)},\"name\":${q(o.name)},\"type\":${q(o.type.name)},\"powerKva\":${o.powerKva},\"cycle\":${q(o.cycle.name)},\"fixedTermPerDay\":${o.fixedTermPerDay},\"priceVazio\":${o.priceVazio},\"priceForaVazio\":${o.priceForaVazio},\"supplyType\":${q(o.supplyType)},\"modality\":${q(o.modality)},\"contractDuration\":${q(o.contractDuration)},\"annualServiceCostEur\":${o.annualServiceCostEur},\"conditions\":[${o.conditions.joinToString(","){"{\"kind\":${q(it.kind.name)},\"description\":${q(it.description)}}" }}],\"promotions\":[${o.promotions.joinToString(","){"{\"description\":${q(it.description)},\"months\":${it.months},\"monthlyDiscountEur\":${it.monthlyDiscountEur},\"energyDiscountPercent\":${it.energyDiscountPercent},\"fixedDiscountPercent\":${it.fixedDiscountPercent},\"oneOffCreditEur\":${it.oneOffCreditEur}}" }}],\"packs\":[${o.packs.joinToString(","){"{\"name\":${q(it.name)},\"monthlyCostEur\":${it.monthlyCostEur},\"mandatory\":${it.mandatory},\"description\":${q(it.description)}}" }}],\"discounts\":[${o.discounts.joinToString(","){"{\"description\":${q(it.description)},\"monthlyEur\":${it.monthlyEur},\"months\":${it.months},\"oneOffEur\":${it.oneOffEur},\"requiresCode\":${it.requiresCode}}" }}]$idx,\"validFrom\":${q(o.validFrom)},\"validTo\":${q(o.validTo)},\"provenance\":${p(o.provenance)}}"
  }
  return "{\"schemaVersion\":${c.schemaVersion},\"catalogVersion\":${q(c.catalogVersion)},\"generatedAt\":${q(c.generatedAt)},\"provenance\":${p(c.provenance)},\"offers\":[$offers]}"
 }
}
private class JsonParser(private val s:String){private var i=0
 fun parse():Any?{val v=value();ws();require(i==s.length){"JSON extra"};return v}
 private fun ws(){while(i<s.length&&s[i].isWhitespace())i++}
 private fun value():Any?{ws();return when(s.getOrNull(i)){ '{'->obj();'['->arr();'"'->str();'t'->{lit("true");true};'f'->{lit("false");false};'n'->{lit("null");null};else->num()}}
 private fun lit(x:String){require(s.startsWith(x,i));i+=x.length}
 private fun obj():Map<String,Any?>{i++;val m=linkedMapOf<String,Any?>();ws();if(s.getOrNull(i)=='}'){i++;return m};while(true){ws();val k=str();ws();require(s[i++]==':');m[k]=value();ws();when(s[i++]){','->continue;'}'->return m;else->error("JSON object")}}}
 private fun arr():List<Any?>{i++;val l=mutableListOf<Any?>();ws();if(s.getOrNull(i)==']'){i++;return l};while(true){l+=value();ws();when(s[i++]){','->continue;']'->return l;else->error("JSON array")}}}
 private fun str():String{require(s[i++]=='"');val b=StringBuilder();while(i<s.length){val c=s[i++];when(c){'"'->return b.toString();'\\'->when(val e=s[i++]){'n'->b.append('\n');'r'->b.append('\r');'t'->b.append('\t');'u'->{b.append(s.substring(i,i+4).toInt(16).toChar());i+=4};else->b.append(e)};else->b.append(c)}};error("string JSON")}
 private fun num():Double{val st=i;while(i<s.length&&s[i] in "-+0123456789.eE")i++;return s.substring(st,i).toDouble()}
}
