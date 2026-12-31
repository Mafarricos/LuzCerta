package pt.mafarricos.luzcerta.domain.model
import java.time.LocalDate
import kotlin.math.abs
enum class IssueSeverity { ERROR, WARNING }
data class CatalogIssue(val severity: IssueSeverity, val offerId: String, val message: String)
data class ValidationReport(val issues: List<CatalogIssue>) {
 val errors get()=issues.filter{it.severity==IssueSeverity.ERROR}
 val warnings get()=issues.filter{it.severity==IssueSeverity.WARNING}
 val accepted get()=errors.isEmpty()

 /** Resumo agrupado por motivo (contagens), nunca repete a mesma frase. */
 fun summary(maxReasons: Int = 4): String {
  fun grouped(list: List<CatalogIssue>): String {
   if (list.isEmpty()) return ""
   val counts = list.groupingBy { it.message }.eachCount().entries
    .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
   val shown = counts.take(maxReasons).joinToString("; ") {
    if (it.value > 1) "${it.key} ×${it.value}" else it.key }
   val rest = counts.drop(maxReasons).sumOf { it.value }
   return if (rest > 0) "$shown; outras ×$rest" else shown
  }
  return listOf(grouped(errors), grouped(warnings)).filter { it.isNotBlank() }.joinToString("; ")
 }
}

/**
 * Resultado do saneamento por oferta: ofertas inválidas são descartadas
 * (ou corrigidas quando a correção é conservadora) sem bloquear as restantes.
 * [accepted] só é falso por erro estrutural do catálogo ou zero ofertas válidas.
 */
data class SanitizedCatalog(
 val catalog: TariffCatalog,
 val report: ValidationReport,
 val droppedOffers: Int,
 val correctedOffers: Int,
 val catalogErrors: List<CatalogIssue>
) {
 val accepted get() = catalogErrors.isEmpty() && catalog.offers.isNotEmpty()
 val summary: String get() {
  val parts = mutableListOf<String>()
  if (catalogErrors.isNotEmpty()) parts += "catálogo inválido: " +
   ValidationReport(catalogErrors).summary()
  if (droppedOffers > 0) parts += "$droppedOffers " +
   (if (droppedOffers == 1) "oferta descartada" else "ofertas descartadas") +
   " (" + ValidationReport(report.errors).summary() + ")"
  if (correctedOffers > 0) parts += "$correctedOffers " +
   (if (correctedOffers == 1) "oferta corrigida" else "ofertas corrigidas") +
   " (" + ValidationReport(report.warnings).summary() + ")"
  return parts.joinToString("; ")
 }
}
object CatalogValidator {
 private val powers=setOf(1.15,2.3,3.45,4.6,5.75,6.9,10.35,13.8,17.25,20.7)
 fun validate(c: TariffCatalog, today: LocalDate=LocalDate.now()): ValidationReport {
  val out=mutableListOf<CatalogIssue>()
  fun e(id:String,m:String){out+=CatalogIssue(IssueSeverity.ERROR,id,m)}
  fun w(id:String,m:String){out+=CatalogIssue(IssueSeverity.WARNING,id,m)}
  if(c.schemaVersion!=1)e("catalog","schemaVersion não suportada: ${c.schemaVersion}")
  if(c.catalogVersion.isBlank())e("catalog","catalogVersion em falta")
  if(c.generatedAt.isBlank())e("catalog","generatedAt em falta")
  if(c.provenance.sourceName.isBlank())e("catalog","fonte do catálogo em falta")
  if(c.offers.isEmpty())e("catalog","catálogo sem ofertas")
  val seen=mutableSetOf<String>()
  c.offers.forEach{o->
   if(!seen.add(o.id))e(o.id,"id duplicado")
   if(o.id.isBlank()||o.supplier.isBlank()||o.name.isBlank())e(o.id,"identidade incompleta")
   if(powers.none{abs(it-o.powerKva)<.001})e(o.id,"potência BTN inválida ${o.powerKva}")
   if(o.fixedTermPerDay<0||o.fixedTermPerDay>4)e(o.id,"termo fixo implausível")
   if(o.provenance.sourceName.isBlank()||o.provenance.sourceUrl.isBlank())e(o.id,"proveniência/fonte em falta")
   if(!o.provenance.sourceUrl.startsWith("https://"))e(o.id,"fonte não HTTPS")
   if(o.provenance.updatedAt.isBlank())w(o.id,"data de atualização da oferta em falta")
   listOf(o.validFrom,o.validTo,o.provenance.updatedAt).filter{it.isNotBlank()}.forEach{
     if(runCatching{LocalDate.parse(it.take(10))}.isFailure)e(o.id,"data inválida: $it")}
   if(o.validTo.isNotBlank()&&runCatching{LocalDate.parse(o.validTo.take(10)).isBefore(today)}.getOrDefault(false))e(o.id,"oferta expirada")
   when(o.type){
    TariffType.FIXED->{if(o.priceForaVazio<=0||o.priceForaVazio>.8||o.priceVazio<0||o.priceVazio>.8)e(o.id,"preço fixo implausível")}
    else->{val f=o.indexed;if(f==null)e(o.id,"fórmula indexada em falta") else {
      if(f.alpha<=0||f.alpha>3)e(o.id,"alpha implausível")
      if(f.adderEurKwh<-.2||f.adderEurKwh>.5)e(o.id,"adder implausível")
      if(f.lossesPercent<0||f.lossesPercent>30)e(o.id,"perdas implausíveis")
      if(f.formulaText.isBlank())w(o.id,"texto da fórmula em falta")
    }}
   }
   if(o.annualServiceCostEur<0||o.annualServiceCostEur>1000)e(o.id,"custo serviços implausível")
   o.packs.forEach{if(it.monthlyCostEur<0||it.monthlyCostEur>200)e(o.id,"pack implausível")}
   o.promotions.forEach{if(it.energyDiscountPercent !in 0.0..100.0||it.fixedDiscountPercent !in 0.0..100.0)e(o.id,"desconto percentual inválido")}
  }
  return ValidationReport(out)
 }
 /**
  * Valida oferta a oferta. Correções conservadoras (remover pack opcional,
  * promoção/desconto inválido ou data de atualização inválida) mantêm a
  * oferta sem a poder tornar artificialmente mais barata. Qualquer outro
  * problema — incluindo custo de serviços implausível, cujo valor real é
  * desconhecido — descarta só essa oferta; as restantes seguem.
  */
 fun sanitize(c: TariffCatalog, today: LocalDate = LocalDate.now()): SanitizedCatalog {
  val catalogErrors = mutableListOf<CatalogIssue>()
  fun ce(m: String) { catalogErrors += CatalogIssue(IssueSeverity.ERROR, "catalog", m) }
  if (c.schemaVersion != 1) ce("schemaVersion não suportada: ${c.schemaVersion}")
  if (c.catalogVersion.isBlank()) ce("catalogVersion em falta")
  if (c.generatedAt.isBlank()) ce("generatedAt em falta")
  if (c.provenance.sourceName.isBlank()) ce("fonte do catálogo em falta")
  if (c.offers.isEmpty()) ce("catálogo sem ofertas")

  val issues = mutableListOf<CatalogIssue>()
  val kept = mutableListOf<CatalogOffer>()
  val keptIds = mutableSetOf<String>()
  var dropped = 0; var corrected = 0

  for (original in c.offers) {
   var o = original
   val fixes = mutableListOf<String>()
   fun invalidDate(s: String) = s.isNotBlank() &&
    runCatching { LocalDate.parse(s.take(10)) }.isFailure

   // Correções conservadoras primeiro.
   val packs = o.packs.filter { pack ->
    val ok = pack.monthlyCostEur.isFinite() && pack.monthlyCostEur in 0.0..200.0
    if (!ok && !pack.mandatory) fixes += "pack opcional implausível removido"
    ok || pack.mandatory
   }
   if (packs != o.packs) o = o.copy(packs = packs)
   val promotions = o.promotions.filter { promo ->
    val ok = promo.energyDiscountPercent.isFinite() && promo.energyDiscountPercent in 0.0..100.0 &&
     promo.fixedDiscountPercent.isFinite() && promo.fixedDiscountPercent in 0.0..100.0 &&
     promo.monthlyDiscountEur.isFinite() && promo.monthlyDiscountEur >= 0 &&
     promo.oneOffCreditEur.isFinite() && promo.oneOffCreditEur >= 0
    if (!ok) fixes += "promoção inválida removida"
    ok
   }
   if (promotions != o.promotions) o = o.copy(promotions = promotions)
   val discounts = o.discounts.filter { d ->
    val ok = d.monthlyEur.isFinite() && d.monthlyEur >= 0 &&
     d.oneOffEur.isFinite() && d.oneOffEur >= 0
    if (!ok) fixes += "desconto inválido removido"
    ok
   }
   if (discounts != o.discounts) o = o.copy(discounts = discounts)
   if (invalidDate(o.provenance.updatedAt)) {
    o = o.copy(provenance = o.provenance.copy(updatedAt = ""))
    fixes += "data de atualização inválida removida"
   }
   if (invalidDate(o.validFrom)) {
    o = o.copy(validFrom = ""); fixes += "data de início inválida removida"
   }

   // Problemas que obrigam a descartar só esta oferta.
   val reasons = mutableListOf<String>()
   if (o.id.isBlank() || o.supplier.isBlank() || o.name.isBlank()) reasons += "identidade incompleta"
   else if (o.id in keptIds) reasons += "id duplicado"
   if (!o.powerKva.isFinite() || powers.none { abs(it - o.powerKva) < .001 })
    reasons += "potência BTN inválida"
   if (!o.fixedTermPerDay.isFinite() || o.fixedTermPerDay < 0 || o.fixedTermPerDay > 4)
    reasons += "termo fixo implausível"
   if (o.provenance.sourceName.isBlank() || o.provenance.sourceUrl.isBlank())
    reasons += "proveniência/fonte em falta"
   else if (!o.provenance.sourceUrl.startsWith("https://")) reasons += "fonte não HTTPS"
   if (invalidDate(o.validTo)) reasons += "data de fim inválida"
   else if (o.validTo.isNotBlank() &&
    runCatching { LocalDate.parse(o.validTo.take(10)).isBefore(today) }.getOrDefault(false))
    reasons += "oferta expirada"
   when (o.type) {
    TariffType.FIXED -> if (!o.priceForaVazio.isFinite() || o.priceForaVazio <= 0 ||
     o.priceForaVazio > .8 || !o.priceVazio.isFinite() || o.priceVazio < 0 || o.priceVazio > .8)
     reasons += "preço fixo implausível"
    else -> {
     val f = o.indexed
     if (f == null) reasons += "fórmula indexada em falta" else {
      if (!f.alpha.isFinite() || f.alpha <= 0 || f.alpha > 3) reasons += "alpha implausível"
      if (!f.adderEurKwh.isFinite() || f.adderEurKwh < -.2 || f.adderEurKwh > .5)
       reasons += "adder implausível"
      if (!f.lossesPercent.isFinite() || f.lossesPercent < 0 || f.lossesPercent > 30)
       reasons += "perdas implausíveis"
     }
    }
   }
   if (!o.annualServiceCostEur.isFinite() || o.annualServiceCostEur < 0 ||
    o.annualServiceCostEur > 1000) reasons += "custo serviços implausível"
   if (o.packs.any { !it.monthlyCostEur.isFinite() || it.monthlyCostEur < 0 || it.monthlyCostEur > 200 })
    reasons += "pack implausível"

   if (reasons.isNotEmpty()) {
    dropped++
    reasons.distinct().forEach { issues += CatalogIssue(IssueSeverity.ERROR, o.id, it) }
   } else {
    kept += o; keptIds += o.id
    if (fixes.isNotEmpty()) {
     corrected++
     fixes.distinct().forEach { issues += CatalogIssue(IssueSeverity.WARNING, o.id, it) }
    }
   }
  }
  return SanitizedCatalog(c.copy(offers = kept), ValidationReport(issues),
   dropped, corrected, catalogErrors)
 }
}
data class CatalogDiff(val added:List<String>,val removed:List<String>,val changed:List<String>,val unchanged:Int)
object CatalogDiffer {
 fun diff(old:TariffCatalog?,new:TariffCatalog):CatalogDiff{
  if(old==null)return CatalogDiff(new.offers.map{it.id},emptyList(),emptyList(),0)
  val a=old.offers.associateBy{it.id};val b=new.offers.associateBy{it.id}
  return CatalogDiff((b.keys-a.keys).sorted(),(a.keys-b.keys).sorted(),
   b.keys.intersect(a.keys).filter{a[it]!=b[it]}.sorted(),b.keys.intersect(a.keys).count{a[it]==b[it]})
 }
}
