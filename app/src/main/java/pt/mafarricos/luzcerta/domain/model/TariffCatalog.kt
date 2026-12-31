package pt.mafarricos.luzcerta.domain.model

enum class TariffType(val label: String) {
    FIXED("Fixo"), INDEXED_AVERAGE("Indexado média"), INDEXED_QUARTER_HOURLY("Indexado quarto-horário")
}
enum class ConditionKind { LOYALTY, CONDITIONAL, NEW_CUSTOMERS, GREEN, DIRECT_DEBIT, ELECTRONIC_INVOICE, OTHER }
data class OfferCondition(val kind: ConditionKind, val description: String)
data class Promotion(val description: String, val months: Int? = null, val monthlyDiscountEur: Double = 0.0,
    val energyDiscountPercent: Double = 0.0, val fixedDiscountPercent: Double = 0.0, val oneOffCreditEur: Double = 0.0)
data class ServicePack(val name: String, val monthlyCostEur: Double, val mandatory: Boolean = true, val description: String = "")
data class OfferDiscount(val description: String, val monthlyEur: Double = 0.0, val months: Int? = null,
    val oneOffEur: Double = 0.0, val requiresCode: Boolean = false)
data class Provenance(val sourceName: String, val sourceUrl: String = "", val updatedAt: String = "",
    val retrievedAt: String = "", val note: String = "")
data class IndexedFormula(
    val alpha: Double = 1.0, val adderEurKwh: Double = 0.0, val lossesPercent: Double = 0.0,
    val tarVazioEurKwh: Double = 0.0, val tarForaVazioEurKwh: Double = 0.0,
    val regulationEurKwh: Double = 0.0, val socialTariffFinancingEurKwh: Double = 0.0,
    val omieReferenceEurMwh: Double? = null, val formulaText: String = ""
)
data class CatalogOffer(
    val id: String, val supplier: String, val name: String, val type: TariffType,
    val powerKva: Double, val cycle: CountingCycle, val fixedTermPerDay: Double,
    val priceVazio: Double = 0.0, val priceForaVazio: Double = 0.0,
    val supplyType: String = "ELE", val modality: String = "", val contractDuration: String = "",
    val annualServiceCostEur: Double = 0.0, val conditions: List<OfferCondition> = emptyList(),
    val promotions: List<Promotion> = emptyList(), val packs: List<ServicePack> = emptyList(),
    val discounts: List<OfferDiscount> = emptyList(), val indexed: IndexedFormula? = null,
    val validFrom: String = "", val validTo: String = "", val provenance: Provenance
) {
    fun toErseOffer(effectiveVazio: Double = priceVazio, effectiveForaVazio: Double = priceForaVazio) = ErseOffer(
        code=id, supplier=supplier, proposalName=name, modality=modality, contractDuration=contractDuration,
        supplyType=supplyType, powerKva=powerKva, cycle=cycle, fixedTermPerDay=fixedTermPerDay,
        priceVazio=effectiveVazio, priceForaVazio=effectiveForaVazio, annualServiceCostEur=annualServiceCostEur,
        catalog=this)
    val badges: List<String> get() = buildList {
        add(type.label)
        if (conditions.any { it.kind==ConditionKind.LOYALTY }) add("Fidelização")
        if (conditions.any { it.kind==ConditionKind.CONDITIONAL }) add("Condicionada")
        if (conditions.any { it.kind==ConditionKind.NEW_CUSTOMERS }) add("Novos clientes")
        if (promotions.isNotEmpty()) add("Promoção")
        if (packs.isNotEmpty()) add("Pack")
        if (discounts.isNotEmpty()) add("Desconto")
    }
}
data class TariffCatalog(val schemaVersion: Int, val catalogVersion: String, val generatedAt: String,
    val provenance: Provenance, val offers: List<CatalogOffer>)
data class CatalogFilters(val types: Set<TariffType> = TariffType.entries.toSet(),
    val hideLoyalty: Boolean=false, val hideConditional: Boolean=false,
    val hideNewCustomers: Boolean=false, val hidePacks: Boolean=false, val hidePromotions: Boolean=false) {
    fun accepts(o: CatalogOffer): Boolean = o.type in types &&
        !(hideLoyalty && o.conditions.any{it.kind==ConditionKind.LOYALTY}) &&
        !(hideConditional && o.conditions.any{it.kind==ConditionKind.CONDITIONAL}) &&
        !(hideNewCustomers && o.conditions.any{it.kind==ConditionKind.NEW_CUSTOMERS}) &&
        !(hidePacks && o.packs.isNotEmpty()) && !(hidePromotions && o.promotions.isNotEmpty())
}
data class OmieSnapshot(val averageEurMwh: Double, val quarterHourlyEurMwh: List<Double>,
    val firstDate: String, val lastDate: String, val days: Int, val sourceUrl: String)
