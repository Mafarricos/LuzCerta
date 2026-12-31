# Catálogo tarifário LuzCerta — coletores automáticos

Não é catálogo manual nem cópia de bases de terceiros. Os coletores leem as
fontes públicas originais e geram JSON schema v1 validado:

- **ERSE** — pacote CSV oficial do Simulador de Preços (ofertas reportadas
  pelos comercializadores): preços por potência/ciclo, condições,
  fidelização, novos clientes, restrições, serviços, reembolsos e descontos
  novo cliente, validade e links ficha/oferta. Ofertas indexadas ERSE só
  trazem preço estimado, sem fórmula: são excluídas do catálogo enriquecido
  (não inventamos fórmula) e continuam no fallback ERSE ao vivo da app.
- **OMIE PT** — `marginalpdbcpt` oficial, média recente e quarto-horário
  na app.
- **Comercializadores** — documentos oficiais: Galp Plano Flexível (PDF, Ci
  e tabela de potência), Coopérnico FAQ e Repsol condições particulares.
  Cada coletor respeita `robots.txt`, valida campos obrigatórios e falha
  fechado: parser sem dados = fonte reportada como falhada, zero invenção.
  TAR energia vem da tabela oficial Galp/ERSE quando parseável.

## Como corre hoje (sem promessas)

Não há workflow agendado de recolha nem catálogo incluído na app neste
repositório. O que existe:

- **Na app**: os coletores correm no dispositivo quando pedes atualização;
  a app usa, por ordem, o URL de catálogo remoto que configurares (se
  configurares), a cache offline da última recolha e, em último caso, o
  fallback ERSE oficial ao vivo. Indexados calculam com OMIE PT ao
  vivo/cache na app.
- **No PC** (Python 3, só biblioteca padrão):

  ```bash
  python3 tools/collect_catalog.py --out catalog.json --report report.json
  python3 tools/catalog_tool.py validate catalog.json
  python3 tools/catalog_tool.py review catalog.json
  python3 tools/catalog_tool.py diff antigo.json catalog.json
  ```

  `catalog.json`/`report.json` gerados são ignorados pelo git
  (ver `.gitignore`); publica-os onde quiseres e aponta o URL na app.

Exemplo mínimo de estrutura (sem ofertas):
[catalogo-exemplo-vazio.json](catalogo-exemplo-vazio.json).
Relatório de uma recolha real de referência (2026-12-20, só contagens e
fontes públicas): [collect-report-2026-12-20.json](collect-report-2026-12-20.json).
