# Avisos de terceiros / Third-party notices

O código do LuzCerta é MIT (ver [LICENSE](LICENSE)). As dependências e os
dados abaixo **não** são cobertos por essa licença e mantêm os termos dos
respetivos titulares.

## Bibliotecas

- AndroidX / Jetpack Compose / Material 3 — Apache License 2.0 (Google).
- Kotlin e kotlinx-coroutines — Apache License 2.0 (JetBrains).
- OkHttp — Apache License 2.0 (Square).
- PDFBox-Android (`com.tom-roush:pdfbox-android`) — Apache License 2.0.
- Google ML Kit (Text Recognition e GenAI Prompt API) — termos do
  [Google ML Kit](https://developers.google.com/ml-kit/terms). O ML Kit pode
  recolher métricas de utilização e diagnóstico nos termos aí descritos,
  mesmo quando a inferência corre no dispositivo.
- LiteRT / LiteRT-LM (`com.google.ai.edge.litertlm`, runtime NPU Google
  Tensor) — Apache License 2.0 (Google), sem prejuízo dos termos do modelo
  usado com eles.
- JUnit (só testes) — Eclipse Public License 1.0.

## Modelos de IA (não incluídos neste repositório)

- **Gemini Nano** corre via Android AICore nos dispositivos que o suportam;
  o modelo é gerido/descarregado pelo sistema (Google), não vem neste repo.
- **Gemma** (`.litertlm`) é importado pelo utilizador a partir da fonte que
  escolher e está sujeito aos
  [termos de utilização do Gemma](https://ai.google.dev/gemma/terms) e à
  licença do modelo concreto descarregado. Nenhum ficheiro de modelo é
  distribuído aqui.

## Dados e fontes públicas

- **ERSE** — ofertas do Simulador de Preços de Energia
  (<https://simuladorprecos.erse.pt>), reportadas pelos comercializadores.
- **OMIE** — preços do mercado diário (`marginalpdbcpt`),
  <https://www.omie.es>.
- Documentos públicos oficiais dos comercializadores citados nos coletores
  (ex.: tabelas de preços Galp, FAQ Coopérnico, condições Repsol/Endesa).
  Os coletores leem essas fontes no momento da recolha, respeitando
  `robots.txt`; nenhum documento de terceiros é redistribuído neste repo.

## Marcas

ERSE, OMIE, E-REDES, Galp, Goldenergy, EDP, Endesa, Iberdrola, Repsol,
Coopérnico e restantes nomes de comercializadores, bem como Google, Pixel,
Gemini, Gemma e ML Kit, são marcas dos respetivos titulares. O LuzCerta é
um projeto independente, sem afiliação nem endosso dessas entidades.
