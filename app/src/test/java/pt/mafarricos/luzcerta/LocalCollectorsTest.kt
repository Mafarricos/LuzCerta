package pt.mafarricos.luzcerta

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import pt.mafarricos.luzcerta.data.catalog.CatalogFallback
import pt.mafarricos.luzcerta.data.catalog.LocalCollectors
import pt.mafarricos.luzcerta.domain.model.TariffType
import java.io.ByteArrayOutputStream
import java.net.SocketTimeoutException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LocalCollectorsTest {
    @Test fun erseEnrichedAndIndexedExcluded() {
        val cond = LocalCollectors.parseCsv(
            "COD_Proposta;NomeProposta;Segmento;Fornecimento;FiltroFidelização;TxTFidelização;FiltroNovosClientes;FiltroPrecosIndex_ELE;Data fim\n" +
            "A1;Plano X;Dom;ELE;S;12 meses;S;N;31/12/2026\n" +
            "B2;Indexado Y;Dom;ELE;N;;N;S;31/12/2026")
        val price = LocalCollectors.parseCsv(
            "COM;Pot_Cont;COD_Proposta;Contagem;TF;TV|TVFV|TVP;TVV|TVC\n" +
            "GOLD;6,9;A1;2;0,3300;0,1980;0,1020\n" +
            "GOLD;6,9;B2;2;0,3000;0,1500;0,0900")
        val (offers, excluded) = LocalCollectors.parseErse(cond, price, "https://example.pt", "2026-12-18")
        assertEquals(1, offers.size); assertEquals(1, excluded)
        assertEquals("Goldenergy", offers[0].supplier)
        assertEquals(2, offers[0].conditions.size)
        assertEquals(0.1020, offers[0].priceVazio, 1e-9)
    }
    @Test fun galpParse() {
        val tar = LocalCollectors.parseTar("acesso 0,0607 simples 0,0835 fora 0,0158 vazio")!!
        val text = "Ci 0,0191 €/kWh válido até 31 de dezembro de 2026\n" +
            LocalCollectors.POWERS.joinToString("\n") { "%.2f kVA 0,3%03d".format(it, (it * 10).toInt()).replace(".", ",") }
        val offers = LocalCollectors.parseGalp(text, tar)
        assertEquals(20, offers.size)
        assertTrue(offers.all { it.type == TariffType.INDEXED_QUARTER_HOURLY })
    }
    @Test fun tarEGalpExtracaoRealPorColunas() {
        // Excerto fiel da extração PDFBox/pdftotext dos PDFs oficiais Galp:
        // valores TAR repetidos por potência e potências/termos em blocos.
        val tarText = "TARIFAS DE ACESSO ÀS REDES – TABELA DE PREÇOS\n" +
            "1,15\n2,30\n3,45\n4,60\n5,75\n6,90\n10,35\n13,80\n17,25\n20,70\n" +
            "0,0573\n0,1145\n0,1718\n0,2291\n0,2864\n0,3436\n0,5154\n0,6872\n0,8591\n1,0309\n" +
            "Tarifa Simples Energia (€/kWh)\nEnergia fora de vazio (€/kWh)\nEnergia vazio (€/kWh)\n" +
            "0,0607\n".repeat(10) + "0,0835\n".repeat(10) + "0,0158\n".repeat(10)
        val tar = LocalCollectors.parseTar(tarText)!!
        assertEquals(0.0607, tar.simples, 1e-9)
        assertEquals(0.0835, tar.fora, 1e-9)
        assertEquals(0.0158, tar.vazio, 1e-9)
        val galpText = "Campanha válida para adesões até 31 de dezembro de 2026\n" +
            "1,15\n2,30\n3,45\n4,60\n5,75\n6,90\n10,35\n13,80\n17,25\n20,70\n27,60\n34,50\n41,40\n" +
            "0,1613\n0,2153\n0,2380\n0,3041\n0,3728\n0,4743\n0,6732\n0,8833\n1,0844\n1,2957\n1,6937\n2,1072\n2,5209\n" +
            "Ci é de 0,0191€/kWh"
        val offers = LocalCollectors.parseGalp(galpText, tar)
        assertEquals(20, offers.size)
        assertEquals(0.4743, offers.first { it.powerKva == 6.9 }.fixedTermPerDay, 1e-9)
        assertTrue(offers.all { it.indexed != null })
    }
    @Test(expected = IllegalArgumentException::class) fun galpFailsClosed() {
        LocalCollectors.parseGalp("sem ci nem tabela", LocalCollectors.Tar(0.0607, 0.0835, 0.0158, "x"))
    }

    @Test fun repsolColunas13PotenciasEErseEquipamentoUnico() {
        val tar = LocalCollectors.Tar(0.0607,0.0835,0.0158,"x")
        val repsol = "FA = Fator de adequação 1,03 QTarifa = 0,02109\n" +
          "1,15 2,30 3,45 4,60 5,75 6,90 10,35 13,80 17,25 20,70 27,60 34,50 41,40 " +
          "0,2823 0,3395 0,3968 0,4041 0,4614 0,5186 0,6904 0,8622 1,0341 1,2059 1,4998 1,8310 2,1622"
        val offers = LocalCollectors.parseRepsol(repsol, tar)
        assertEquals(20, offers.size); assertEquals(0.5186, offers.first{it.powerKva==6.9}.fixedTermPerDay,1e-9)
        val cond = LocalCollectors.parseCsv("COD_Proposta;NomeProposta;Segmento;Fornecimento;FiltroPrecosIndex_ELE;FiltroServicosAdic;CustoServicos_s/IVA (€/ano);TxTServicoAdic;Data fim\nS1;Solar;Dom;ELE;N;S;1960,98;Aquisição bateria solar pronto pagamento;31/12/2026")
        val price = LocalCollectors.parseCsv("COM;Pot_Cont;COD_Proposta;Contagem;TF;TV|TVFV|TVP;TVV|TVC\nEDPC;6,9;S1;2;0,4;0,2;0,1")
        val (erse,_) = LocalCollectors.parseErse(cond,price,"https://example.pt")
        assertEquals(1,erse.size); assertEquals(0.0,erse[0].annualServiceCostEur,1e-9)
    }
    @Test fun endesaDinamicaECoopFin() {
        val rows = listOf("1,15 0,1273 0,0361 0,164384 0,123673","2,3 0,1845 0,0722 0,164384 0,123673","3,45 0,2418 0,1083 0,164384 0,123673","4,6 0,2991 0,1444 0,164384 0,123673","5,75 0,3564 0,1806 0,164384 0,123673","6,9 0,4136 0,2166 0,164384 0,123673").joinToString("\n")
        val endesa = LocalCollectors.parseEndesaDynamic("Tarifa Dinâmica Fatura = (CG + TP) * d\n"+rows)
        assertEquals(6,endesa.size); assertEquals(0.6302,endesa.last().fixedTermPerDay,1e-9)
    }
    @Test fun userAgentEHeadersSaoAscii() {
        // Regressão 0.3.3: "públicas" (ú) fazia o OkHttp rejeitar o pedido
        // antes de qualquer recolha. Headers têm de ser ASCII imprimível.
        assertTrue(LocalCollectors.UA.all { it.code in 32..126 })
        val request = LocalCollectors.request("https://example.pt/fonte")
        assertEquals(LocalCollectors.UA, request.header("User-Agent"))
        for (name in request.headers.names()) {
            assertTrue(name.all { it.code in 33..126 })
            for (value in request.headers.values(name))
                assertTrue(value.all { it.code in 32..126 })
        }
    }

    private fun fixtureClient(handler: (String) -> Pair<Int, ByteArray>): Pair<OkHttpClient, MutableList<String?>> {
        val seenAgents = mutableListOf<String?>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            seenAgents += chain.request().header("User-Agent")
            val (code, body) = handler(chain.request().url.toString())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(code).message("fixture")
                .body(body.toResponseBody("application/octet-stream".toMediaType())).build()
        }.build()
        return client to seenAgents
    }

    @Test fun coletorErseComRespostasFixture() {
        val cond = "COD_Proposta;NomeProposta;Segmento;Fornecimento;FiltroPrecosIndex_ELE;Data fim\n" +
            "A1;Plano X;Dom;ELE;N;31/12/2026"
        val price = "COM;Pot_Cont;COD_Proposta;Contagem;TF;TV|TVFV|TVP;TVV|TVC\n" +
            "GOLD;6,9;A1;2;0,3300;0,1980;0,1020"
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                z.putNextEntry(ZipEntry("CondComerciais.csv")); z.write(cond.toByteArray()); z.closeEntry()
                z.putNextEntry(ZipEntry("Precos_ELEGN.csv")); z.write(price.toByteArray()); z.closeEntry()
            }
        }.toByteArray()
        val (client, agents) = fixtureClient { url ->
            if (url.endsWith("Settings.json"))
                200 to """{"csvPath":"https://example.pt/dados20261218.zip"}""".toByteArray()
            else 200 to zip
        }
        val (offers, info) = LocalCollectors.collectErse(client)
        assertEquals(1, offers.size)
        assertEquals("Goldenergy", offers[0].supplier)
        assertTrue(info.contains("2026-12-18"))
        assertEquals(2, agents.size)
        assertTrue(agents.all { it == LocalCollectors.UA })
    }

    @Test fun fetchHttpErroFalhaFechado() {
        var calls = 0
        val (client, _) = fixtureClient { calls++; 503 to "indisponível".toByteArray() }
        val delays = mutableListOf<Long>()
        val e = assertThrows(IllegalStateException::class.java) {
            LocalCollectors.fetch(client, "https://example.pt/fonte", sleeper = { delays += it })
        }
        assertEquals(3, calls); assertEquals(listOf(2000L, 5000L), delays)
        assertTrue(e.message!!.contains("temporariamente indisponível"))
    }

    @Test fun fetchTimeoutRetryDepoisSucesso() {
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            if (calls < 3) throw SocketTimeoutException("failed to connect to host/1.2.3.4 (port 443) after 15000ms")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("ok")
                .body("dados".toResponseBody("text/plain".toMediaType())).build()
        }.build()
        val delays = mutableListOf<Long>()
        assertEquals("dados", LocalCollectors.fetch(client, "https://example.pt/fonte",
            sleeper = { delays += it }).decodeToString())
        assertEquals(3, calls); assertEquals(listOf(2000L, 5000L), delays)
    }

    @Test fun fetchTimeoutPersistenteMensagemSemIpPorta() {
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor {
            calls++; throw SocketTimeoutException("failed to connect to host/1.2.3.4 (port 443) from /192.168.1.92 (port 52998) after 15000ms")
        }.build()
        val e = assertThrows(IllegalStateException::class.java) {
            LocalCollectors.fetch(client, "https://example.pt/fonte", sleeper = {})
        }
        assertEquals(3, calls)
        assertEquals("a fonte demorou demasiado a responder", e.message)
        assertFalse(e.message!!.contains("1.2.3.4")); assertFalse(e.message!!.contains("443"))
    }

    @Test fun http429SemRetryRespeitaRateLimit() {
        var calls = 0
        val (client, _) = fixtureClient { calls++; 429 to "slow down".toByteArray() }
        val e = assertThrows(IllegalStateException::class.java) {
            LocalCollectors.fetch(client, "https://example.pt/fonte", sleeper = {})
        }
        assertEquals(1, calls)
        assertTrue(e.message!!.contains("limite de pedidos"))
    }

    @Test fun fallbackUsadoSoQuandoPrimarioFalha() = runBlocking {
        var fallbackCalls = 0
        val ok = CatalogFallback.load(primary = { "recolha" }) { fallbackCalls++; "fallback" }
        assertEquals("recolha", ok); assertEquals(0, fallbackCalls)
        val recovered = CatalogFallback.load<String>(
            primary = { throw IllegalStateException("fonte enriquecida falhou") }
        ) { e -> fallbackCalls++; "ERSE: ${e.message}" }
        assertEquals("ERSE: fonte enriquecida falhou", recovered)
        assertEquals(1, fallbackCalls)
    }
}
