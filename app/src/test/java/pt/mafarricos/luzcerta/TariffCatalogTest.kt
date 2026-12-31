package pt.mafarricos.luzcerta
import org.junit.Assert.*
import org.junit.Test
import pt.mafarricos.luzcerta.data.catalog.TariffCatalogCodec
import pt.mafarricos.luzcerta.data.omie.OmieCachePolicy
import pt.mafarricos.luzcerta.data.omie.OmieParser
import pt.mafarricos.luzcerta.domain.calculator.TariffCalculator
import pt.mafarricos.luzcerta.domain.calculator.compareCatalog
import pt.mafarricos.luzcerta.domain.model.*
class TariffCatalogTest{
 private val prov=Provenance("Fonte oficial","https://example.pt/oferta","2026-12-20")
 private fun catalog()=TariffCatalog(1,"v1","2026-12-20T00:00:00Z",prov,listOf(
  CatalogOffer("idx","Teste","Indexado",TariffType.INDEXED_AVERAGE,6.9,CountingCycle.BI_HORARIO,.3,
   conditions=listOf(OfferCondition(ConditionKind.LOYALTY,"12 meses")),
   promotions=listOf(Promotion("promo",6,monthlyDiscountEur=2.0)),
   packs=listOf(ServicePack("Pack",3.0,true)),
   indexed=IndexedFormula(alpha=1.1,adderEurKwh=.01,tarVazioEurKwh=.02,tarForaVazioEurKwh=.08,formulaText="1,1×OMIE+..."),
   provenance=prov)))
 @Test fun codecRoundTripAndValidation(){val c=catalog();val d=TariffCatalogCodec.decode(TariffCatalogCodec.encode(c));assertEquals(c,d);assertTrue(CatalogValidator.validate(c).accepted)}
 @Test fun dubiousRejected(){val bad=catalog().copy(offers=listOf(catalog().offers[0].copy(provenance=Provenance("","",""))));assertFalse(CatalogValidator.validate(bad).accepted)}
 @Test fun diffWorks(){val d=CatalogDiffer.diff(catalog(),catalog().copy(offers=catalog().offers.map{it.copy(name="Novo")}));assertEquals(listOf("idx"),d.changed)}
 @Test fun filtersWork(){assertFalse(CatalogFilters(hideLoyalty=true).accepts(catalog().offers[0]));assertTrue(CatalogFilters().accepts(catalog().offers[0]))}
 @Test fun omieParser(){assertEquals(listOf(100.0,90.5),OmieParser.parse("MARGINALPDBC;\n2026;12;19;1;100,0;\n2026;12;19;2;90,5;\n*"))}
 @Test fun omieCacheDoDiaReusadaSemRefazer30Pedidos(){
  // Regressão 0.3.8: cada comparação refazia 30 pedidos OMIE sequenciais.
  // A recolha começa em ontem, logo cache com último dia ontem é fresca.
  val hoje=java.time.LocalDate.of(2026,12,20)
  assertTrue(OmieCachePolicy.isFresh("2026-12-19",hoje))
  assertTrue(OmieCachePolicy.isFresh("2026-12-20",hoje))
  assertFalse(OmieCachePolicy.isFresh("2026-12-18",hoje))
  assertFalse(OmieCachePolicy.isFresh("",hoje))
  assertFalse(OmieCachePolicy.isFresh("lixo",hoje))
 }
 @Test fun indexedCalculationIncludesPackAndPromo(){
  val inv=InvoiceData("Atual",6.9,CountingCycle.BI_HORARIO,.36,.09,.18,200.0,50.0)
  val omie=OmieSnapshot(100.0,List(96){100.0},"2026-11-20","2026-12-19",30,"omie")
  val r=TariffCalculator.compareCatalog(inv,catalog(),omie).single()
  // vazio .140, fora .200; energia 38; fixo 9; pack3; promo -1 =>49
  assertEquals(49.0,r.monthlyCostEur,.01)
 }
}

class CatalogSanitizeTest {
 private val prov = Provenance("Fonte oficial", "https://example.pt/oferta", "2026-12-20")
 private fun offer(id: String, service: Double = 0.0) = CatalogOffer(
  id, "Teste", "Plano $id", TariffType.FIXED, 6.9, CountingCycle.BI_HORARIO, .36,
  priceVazio = .09, priceForaVazio = .18, annualServiceCostEur = service, provenance = prov)
 private fun catalog(offers: List<CatalogOffer>) =
  TariffCatalog(1, "v1", "2026-12-20T00:00:00Z", prov, offers)

 @Test fun servicoImplausivelDescartaSoEssasOfertas() {
  // Regressão (fixture sintética): muitas ofertas com custo de serviços implausível
  // bloqueavam a recolha inteira com o erro repetido.
  val offers = listOf(offer("ok1"), offer("ok2")) +
   (1..30).map { offer("bad$it", service = 9999.0) }
  val result = CatalogValidator.sanitize(catalog(offers))
  assertTrue(result.accepted)
  assertEquals(listOf("ok1", "ok2"), result.catalog.offers.map { it.id })
  assertEquals(30, result.droppedOffers)
  assertTrue(result.summary.contains("30 ofertas descartadas"))
  assertTrue(result.summary.contains("custo serviços implausível ×30"))
  assertEquals(1, result.summary.split("custo serviços implausível").size - 1)
 }

 @Test fun correcoesConservadorasMantemOferta() {
  val fixable = offer("fix").copy(
   packs = listOf(ServicePack("Opcional mau", 999.0, mandatory = false),
    ServicePack("Bom", 3.0, mandatory = true)),
   promotions = listOf(Promotion("promo má", 6, energyDiscountPercent = 150.0)))
  val mandatoryBad = offer("drop").copy(
   packs = listOf(ServicePack("Obrigatório mau", 999.0, mandatory = true)))
  val result = CatalogValidator.sanitize(catalog(listOf(fixable, mandatoryBad, offer("ok"))))
  assertTrue(result.accepted)
  assertEquals(listOf("fix", "ok"), result.catalog.offers.map { it.id })
  assertEquals(listOf("Bom"), result.catalog.offers[0].packs.map { it.name })
  assertTrue(result.catalog.offers[0].promotions.isEmpty())
  assertEquals(1, result.correctedOffers)
  assertEquals(1, result.droppedOffers)
 }

 @Test fun duplicadoDescartaSoSegundaEZeroValidasRejeita() {
  val dup = CatalogValidator.sanitize(catalog(listOf(offer("a"), offer("a"), offer("b"))))
  assertTrue(dup.accepted)
  assertEquals(listOf("a", "b"), dup.catalog.offers.map { it.id })
  assertTrue(dup.summary.contains("id duplicado"))
  val none = CatalogValidator.sanitize(catalog(listOf(offer("x", service = -5.0))))
  assertFalse(none.accepted)
  assertTrue(none.catalog.offers.isEmpty())
 }

 @Test fun resumoAgrupaSemRepetir() {
  val report = ValidationReport((1..50).map {
   CatalogIssue(IssueSeverity.ERROR, "o$it", "custo serviços implausível") } +
   CatalogIssue(IssueSeverity.ERROR, "z", "oferta expirada"))
  assertEquals("custo serviços implausível ×50; oferta expirada", report.summary())
 }
}
