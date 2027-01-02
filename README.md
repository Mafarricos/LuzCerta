# LuzCerta

App Android para comparar a tua fatura de eletricidade (Portugal) com as
ofertas do simulador da **ERSE**, com o processamento da fatura feito no
dispositivo. Versão atual: **0.4.8** (experimental, em desenvolvimento).

> ⚠️ Projeto independente, sem afiliação com a ERSE, a OMIE, a E-REDES ou
> qualquer comercializador. Os valores são estimativas a partir dos dados
> lidos — confirma sempre preços, condições e validade na ficha oficial da
> oferta antes de mudar de tarifa. Não é aconselhamento financeiro.

## O que faz

- **Entrada**: fatura atual em PDF ou foto (fluxo principal), foto de
  tabela/tarifário, ou introdução manual (potência, preços e consumos).
- **Leitura local**: OCR com ML Kit Text Recognition + parser determinístico
  em Kotlin; opcionalmente, IA local (ver abaixo) ajuda a estruturar os
  campos. Os números finais vêm sempre do cálculo determinístico, nunca da
  aritmética de um LLM, e há guardrails que rejeitam conselhos de IA que
  contradigam o ranking calculado.
- **Comparação**: descarrega as ofertas oficiais da ERSE
  (`simuladorprecos.erse.pt`), calcula custo mensal/anual de cada oferta
  (termo fixo, vazio/fora de vazio, IVA reduzido nos primeiros 200 kWh até
  6,9 kVA, taxas) e ordena.
- **E-REDES**: importação opcional do XLSX mensal/anual (só intervalos
  `Real`), cobertura, repartição vazio/fora/ponta/cheia, picos e potência
  recomendada com margem.
- **Catálogo enriquecido e OMIE**: modelo fixo/indexado, condições e
  promoções a partir de coletores das fontes públicas originais
  (ver [docs/catalogo-tarifario.md](docs/catalogo-tarifario.md)); referência
  OMIE PT para indexados.
- **UI**: Jetpack Compose + Material 3, ícone adaptativo e splash.

## Privacidade e rede — a nuance honesta

«IA local» não significa «sem rede»:

- A **fatura** (PDF/foto) é processada no dispositivo: OCR, parsing e
  cálculo não enviam a fatura para nenhum servidor nosso — não há servidor
  nosso.
- A app **usa a rede** para descarregar dados públicos: ofertas ERSE,
  preços OMIE, documentos oficiais dos comercializadores usados pelos
  coletores e, se configurares um URL de catálogo remoto na app, esse JSON.
- **ML Kit** (OCR e GenAI Prompt API) é uma biblioteca da Google: a
  inferência corre no dispositivo, mas o ML Kit pode enviar métricas de
  utilização/diagnóstico à Google nos termos do
  [ML Kit](https://developers.google.com/ml-kit/terms).
- **Gemini Nano** (via Android AICore, sobretudo Pixel) pode precisar de
  descarregar o modelo através dos serviços da Google. **Gemma local**
  (`.litertlm` via LiteRT-LM) usa um ficheiro de modelo que tu importas;
  nenhum modelo vem incluído neste repositório. Sem IA disponível, o
  fallback OCR + parser + manual funciona na mesma (minSdk 26).

## Pré-requisitos

- JDK 17.
- Android SDK com platform 35 (compileSdk/targetSdk 35, minSdk 26) —
  Android Studio recente trata disto, ou define `ANDROID_HOME`/`sdk.dir`
  em `local.properties` (ignorado pelo git).
- Um dispositivo/emulador Android 8.0+ para correr; Gemini Nano só em
  dispositivos com AICore compatível.

## Compilar e correr

```bash
./gradlew testDebugUnitTest   # testes unitários (fixtures sintéticas)
./gradlew assembleDebug       # APK debug em app/build/outputs/apk/debug/
./gradlew installDebug        # instalar num dispositivo ligado
```

Os scripts do wrapper Gradle (8.9) estão incluídos, mas o ficheiro binário
`gradle/wrapper/gradle-wrapper.jar` ainda não entrou neste repositório
público. Até lá, gera-o uma vez com Gradle instalado
(`gradle wrapper --gradle-version 8.9`) ou usa o Gradle diretamente.
O CI (`.github/workflows/build-apk.yml`) faz esse bootstrap no runner:
instala Gradle 8.9, gera o wrapper se o jar faltar, corre os testes
unitários e compila o APK debug como artefacto, sem secrets de assinatura.
Builds debug usam a debug keystore por defeito do Android. Se existir
`../signing/signing.properties` (fora do repo, ignorado pelo git), a build
debug usa essa keystore estável — útil para atualizar por cima sem
desinstalar. **Nunca** commites keystores nem passwords.

Ferramentas de catálogo (Python 3, só biblioteca padrão):

```bash
python3 tools/collect_catalog.py --out catalog.json --report report.json
python3 tools/catalog_tool.py validate catalog.json
python3 -m unittest discover -s tools -p 'test_*.py'
```

## Estado e limitações

- 0.4.8, experimental: layouts de fatura variam por comercializador e a
  leitura (OCR/IA) pode falhar — a app mostra os campos extraídos para
  confirmares/corrigires antes de comparar.
- Ofertas indexadas da ERSE só trazem preço estimado, sem fórmula: ficam
  fora do catálogo enriquecido e aparecem no fallback ERSE ao vivo.
- Não há release assinada nem publicação em loja neste repositório.
  O CI compila um APK debug (artefacto da run) e corre os testes
  unitários, sem secrets de assinatura; a assinatura debug estável é só local.

## Licença e terceiros

Código sob licença MIT — ver [LICENSE](LICENSE). Bibliotecas, modelos de
IA, fontes de dados e marcas de terceiros: ver [NOTICE.md](NOTICE.md).

## 👨‍💻 About Me and Acknowledgements

Hi, I'm **Carlos Correia**! I'm a technology enthusiast, geek and developer,
passionate for years about the Android TV ecosystem. Over the years I've
advocated and recommended certified Google TV and Android TV devices to
friends, family and the community.

LuzCerta exists because comparing electricity tariffs in Portugal shouldn't
mean uploading your invoice to someone else's server: the invoice is read
and calculated on your own phone, against the official ERSE offers.

### Support my work:
If this app is useful to you and you'd like to support the project:
- 📺 **Subscribe to my YouTube channel:** [@Carlos___Correia](https://www.youtube.com/@Carlos___Correia)
- ⭐ Star this repository and share it with anyone who wants to check their
  electricity bill!

🇵🇹 [Sobre mim e agradecimentos em português](docs/sobre-mim.md)
