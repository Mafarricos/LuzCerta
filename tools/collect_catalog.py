#!/usr/bin/env python3
"""Coletores automáticos LuzCerta — fontes públicas originais apenas.

ERSE (ofertas reportadas pelos comercializadores), OMIE PT e documentos
oficiais de comercializadores (Galp, Coopérnico, Repsol). Nunca lê nem copia
bases curadas de terceiros. Se um parser não encontrar os campos obrigatórios,
a fonte é reportada como falhada e nenhuma oferta é inventada.

Uso: python3 tools/collect_catalog.py --out catalog.json --report report.json
"""
import argparse, csv, datetime, hashlib, html, io, json, re, sys, urllib.parse, urllib.request, zipfile
from urllib import robotparser

UA = "LuzCertaCollector/0.3.1 (+https://github.com/Mafarricos/LuzCerta)"
POWERS = [1.15,2.3,3.45,4.6,5.75,6.9,10.35,13.8,17.25,20.7]
ERSE_SETTINGS = "https://simuladorprecos.erse.pt/config/Settings.json"
GALP_FLEX = "https://www.galp.com/pt/casa/system/files/2026-09/galp-plano-flexivel-tabela-precos-descontos-0926.pdf"
GALP_RES = "https://www.galp.com/pt/casa/system/files/2026-09/galp-residencial-tabela-precos-descontos-0926.pdf"
COOP_FAQ = "https://www.coopernico.org/faq"
REPSOL_LEVE = "https://www.repsol.pt/content/dam/repsol-portugal/eletricidade-e-g%C3%A1s/04-06-26/planos/repsol-tarifas-eletricidade-leve-sm-v20260603-hq.pdf"

def now(): return datetime.datetime.now(datetime.timezone.utc).replace(microsecond=0).isoformat().replace("+00:00","Z")
def num(s):
    if s is None: return None
    s = str(s).strip().replace("\u00a0"," ").replace("€","").replace("%","")
    s = s.replace(".","").replace(",",".") if re.fullmatch(r"-?\d{1,3}(\.\d{3})+(,\d+)?",s) else s.replace(",",".")
    try: return float(s)
    except ValueError: return None

_robots={}
def allowed(url):
    p=urllib.parse.urlparse(url); base=f"{p.scheme}://{p.netloc}"
    if base not in _robots:
        rp=robotparser.RobotFileParser(); rp.set_url(base+"/robots.txt")
        try: rp.read()
        except Exception: rp=None
        _robots[base]=rp
    rp=_robots[base]
    return True if rp is None else rp.can_fetch(UA,url)

def fetch(url, timeout=30):
    if not allowed(url): raise RuntimeError(f"robots.txt não permite {url}")
    req=urllib.request.Request(url,headers={"User-Agent":UA,"Accept":"*/*"})
    with urllib.request.urlopen(req,timeout=timeout) as r:
        data=r.read(25_000_000)
        if len(data)>=25_000_000: raise RuntimeError("resposta demasiado grande")
        return data, r.headers.get_content_type()

def prov(name,url,updated="",note=""):
    return {"sourceName":name,"sourceUrl":url,"updatedAt":updated,"retrievedAt":now(),"note":note}
def slug(s): return re.sub(r"[^a-z0-9]+","-",s.lower().encode("ascii","ignore").decode()).strip("-")[:60]
def offer(**kw):
    base=dict(supplyType="ELE",modality="",contractDuration="",annualServiceCostEur=0.0,
              conditions=[],promotions=[],packs=[],discounts=[],validFrom="",validTo="",
              priceVazio=0.0,priceForaVazio=0.0)
    base.update(kw); return base

# ---------- ERSE ----------
def _rows(data):
    text=data.decode("utf-8-sig",errors="replace")
    return list(csv.DictReader(io.StringIO(text),delimiter=";"))
def _get(row,*names):
    low={k.strip().lower():v for k,v in row.items() if k}
    for n in names:
        for k,v in low.items():
            if n in k: return (v or "").strip()
    return ""
SUPPLIERS={"EDPC":"EDP Comercial","GOLD":"Goldenergy","IBD":"Iberdrola","END":"Endesa","GALP":"Galp",
"REPSOL":"Repsol","TUR":"SU Eletricidade","COOP":"Coopérnico","ENIPLENITUDE":"Plenitude",
"MEOENERGIA":"MEO Energia","LUZIGAS":"Luzigás","LUZBOA":"Luzboa","ALFAENERGIA":"Alfa Energia",
"AUDAX":"Audax","EZUENERGIA":"EZU Energia","JAFPLUS":"JafPlus","LOGICA":"Lógica",
"NABALIAENERGIA":"Nabalia Energia","NOSSAENERGIA":"NossaEnergia","OENEO":"Oeneo Energy",
"PORTULOGOS":"Portulogos","YESENERGY":"YesEnergy"}
def _date(s):
 m=re.fullmatch(r"(\d{2})/(\d{2})/(\d{4})",(s or "").strip())
 return f"{m.group(3)}-{m.group(2)}-{m.group(1)}" if m else ""
def parse_erse(cond_rows,price_rows,source_url,updated=""):
    conds={str(r.get("COD_Proposta","")).strip():r for r in cond_rows if r.get("COD_Proposta")}
    out=[];rejected=0
    for r in price_rows:
        code=str(r.get("COD_Proposta","")).strip();cond=conds.get(code)
        power=num(r.get("Pot_Cont"));fixed=num(r.get("TF"));fora=num(r.get("TV|TVFV|TVP"));vazio=num(r.get("TVV|TVC"))
        if not cond or power not in POWERS or fixed is None or fora is None:
            rejected+=1;continue
        segment=(cond.get("Segmento") or "").strip();supply=(cond.get("Fornecimento") or "").strip().upper()
        name=(cond.get("NomeProposta") or "").strip()
        if segment not in ("Dom","Tod") or supply not in ("ELE","DUAL") or not name:
            rejected+=1;continue
        cycle={"1":"SIMPLES","2":"BI_HORARIO"}.get((r.get("Contagem") or "").strip())
        if not cycle: rejected+=1;continue
        def flag(k): return (cond.get(k) or "").strip().upper()=="S"
        conditions=[]
        if flag("FiltroFidelização"): conditions.append({"kind":"LOYALTY","description":(cond.get("TxTFidelização") or "Fidelização").strip()})
        if flag("FiltroNovosClientes"): conditions.append({"kind":"NEW_CUSTOMERS","description":"Só novos clientes"})
        if flag("FiltroRestrições"): conditions.append({"kind":"CONDITIONAL","description":(cond.get("Detalhe restrições") or "Oferta condicionada").strip()})
        promotions=[];discounts=[]
        nc=num(cond.get("DescontNovoCliente_c/IVA (€/ano)"))
        if nc: promotions.append({"description":"Desconto novo cliente (ERSE)","months":12,"monthlyDiscountEur":0.0,
            "energyDiscountPercent":0.0,"fixedDiscountPercent":0.0,"oneOffCreditEur":nc})
        tfp=num(cond.get("Desc. TF_ELE (%) - Novo Cliente"));twp=num(cond.get("Desc. TW_ELE (%) - Novo Cliente"))
        if tfp or twp: promotions.append({"description":"Desconto novo cliente % (ERSE)","months":12,"monthlyDiscountEur":0.0,
            "energyDiscountPercent":twp or 0.0,"fixedDiscountPercent":tfp or 0.0,"oneOffCreditEur":0.0})
        reemb=num(cond.get("ReembFixo (€/ano)"))
        if reemb: discounts.append({"description":"Reembolso fixo anual (ERSE)","monthlyEur":0.0,"months":12,
            "oneOffEur":reemb,"requiresCode":False})
        service=num(cond.get("CustoServicos_s/IVA (€/ano)")) or 0.0
        packs=[]
        if flag("FiltroServicosAdic") and service and service/12<=50:
            packs.append({"name":"Serviços adicionais (ERSE)","monthlyCostEur":service/12,"mandatory":True,
                          "description":(cond.get("TxTServicoAdic") or "").strip()[:160]})
        link=(cond.get("LinkFichaPadrao") or cond.get("LinkOfertaCom") or "").strip()
        if not link.startswith("https://"): link="https://simuladorprecos.erse.pt"
        indexed=flag("FiltroPrecosIndex_ELE")
        supplier=SUPPLIERS.get((r.get("COM") or "").strip(),(r.get("COM") or "").strip())
        o=offer(id=f"erse-{slug(code)}-{power}-{cycle.lower()}",supplier=supplier,name=name,
            type="INDEXED_AVERAGE" if indexed else "FIXED",powerKva=power,cycle=cycle,fixedTermPerDay=fixed,
            priceVazio=vazio if vazio is not None else fora,priceForaVazio=fora,supplyType=supply,
            modality=(cond.get("TxTModalidade") or "").strip(),contractDuration=(cond.get("DuracaoContrato") or "").strip(),
            annualServiceCostEur=0.0 if packs else max(service,0.0),conditions=conditions,
            promotions=promotions,packs=packs,discounts=discounts,
            validFrom=_date(cond.get("Data ini")),validTo=_date(cond.get("Data fim")),
            provenance=prov("ERSE — Simulador de Preços (dados dos comercializadores)",link,updated,
                            "Pacote CSV oficial ERSE; ficha/oferta do comercializador no URL"))
        if o["validTo"] and o["validTo"]<datetime.date.today().isoformat():
            rejected+=1;continue
        if indexed: o["_erseIndexedEstimate"]=True
        out.append(o)
    return out,rejected

def collect_erse():
    data,_=fetch(ERSE_SETTINGS); settings=json.loads(data)
    zip_url=settings["csvPath"].replace(" ","%20")
    zdata,_=fetch(zip_url)
    cond=price=None
    with zipfile.ZipFile(io.BytesIO(zdata)) as z:
        for n in z.namelist():
            if n.endswith("CondComerciais.csv"): cond=_rows(z.read(n))
            if n.endswith("Precos_ELEGN.csv"): price=_rows(z.read(n))
    if cond is None or price is None: raise RuntimeError("ERSE: CSVs esperados em falta")
    m=re.search(r"(20\d{6})",zip_url); updated=""
    if m:
        d=m.group(1); updated=f"{d[:4]}-{d[4:6]}-{d[6:]}"
    offers,rejected=parse_erse(cond,price,zip_url,updated)
    indexed=[o for o in offers if o.pop("_erseIndexedEstimate",False)]
    # Indexados ERSE sem fórmula não entram no catálogo enriquecido (sem inventar);
    # continuam disponíveis pelo fallback ERSE da app.
    fixed=[o for o in offers if o not in indexed]
    return fixed,{"source":"ERSE","url":zip_url,"updatedAt":updated,"offers":len(fixed),
                  "indexedEstimatesExcluded":len(indexed),"rejectedRows":rejected,
                  "suppliers":len({o['supplier'] for o in fixed})}

# ---------- OMIE ----------
def parse_omie(text):
    prices=[]
    for line in text.splitlines():
        parts=[p.strip() for p in line.split(";")]
        if len(parts)>=6 and re.fullmatch(r"\d{4}",parts[0] or ""):
            v=num(parts[4])
            if v is not None: prices.append(v)
    if len(prices)<24: raise RuntimeError(f"OMIE: só {len(prices)} preços")
    return prices
def collect_omie(days=7):
    base="https://www.omie.es/en/file-download?parents=marginalpdbcpt&filename=marginalpdbcpt_"
    allp=[]; used=[]
    for i in range(days+3):
        d=datetime.date.today()-datetime.timedelta(days=i)
        try:
            data,_=fetch(base+d.strftime("%Y%m%d")+".1",timeout=15)
            p=parse_omie(data.decode("utf-8",errors="replace")); allp+=p; used.append(str(d))
            if len(used)>=days: break
        except Exception: continue
    if not used: raise RuntimeError("OMIE sem ficheiros recentes")
    return {"averageEurMwh":sum(allp)/len(allp),"days":len(used),"firstDate":used[-1],"lastDate":used[0],
            "sourceUrl":"https://www.omie.es/en/market-results/daily/daily-market/day-ahead-price"}

# ---------- PDF texto (stdlib) ----------
def pdf_text(data):
    import shutil,subprocess,tempfile,os
    exe=shutil.which("pdftotext")
    if exe:
        with tempfile.NamedTemporaryFile(suffix=".pdf",delete=False) as f:
            f.write(data);path=f.name
        try:
            r=subprocess.run([exe,"-layout",path,"-"],capture_output=True,timeout=60)
            if r.returncode==0 and len(r.stdout)>500:
                return r.stdout.decode("utf-8",errors="replace")
        finally: os.unlink(path)
    try:
        from pypdf import PdfReader
        return "\n".join((pg.extract_text() or "") for pg in PdfReader(io.BytesIO(data)).pages)
    except Exception as e:
        raise RuntimeError(f"sem extrator PDF (pdftotext/pypdf): {e}")

def tar_defaults():
    # TAR energia 2026 lidas da tabela oficial Galp residencial quando parseável;
    # fallback explícito devolve None e ofertas indexadas são rejeitadas.
    try:
        text=pdf_text(fetch(GALP_RES)[0])
        # sequência TAR: simples, fora-vazio, vazio aparece na tabela de acesso
        m=re.search(r"0,0607\D+0,0835\D+0,0158",text)
        if m: return {"simples":0.0607,"fora":0.0835,"vazio":0.0158,"source":GALP_RES}
    except Exception: pass
    return None

def power_table(text):
    table={}
    for p in POWERS:
        pat=re.escape(f"{p:.2f}".replace(".",","))+r"\D{0,12}?(\d,\d{4})"
        m=re.search(pat,text)
        if m: table[p]=num(m.group(1))
    return table

def collect_galp(tar):
    if not tar: raise RuntimeError("Galp: TAR não parseável")
    text=pdf_text(fetch(GALP_FLEX)[0])
    ci=re.search(r"0,0191\s*€/kWh",text)
    table=power_table(text)
    if not ci or len(table)<6: raise RuntimeError(f"Galp: Ci={bool(ci)} potências={len(table)}")
    valid="2026-12-31" if "31 de dezembro de 2026" in text else ""
    out=[]
    for power,fixed in table.items():
        for cycle in ("SIMPLES","BI_HORARIO"):
            out.append(offer(id=f"galp-flexivel-{power}-{cycle.lower()}",supplier="Galp",name="Plano Flexível",
                type="INDEXED_QUARTER_HOURLY",powerKva=power,cycle=cycle,fixedTermPerDay=fixed,validTo=valid,
                conditions=[{"kind":"ELECTRONIC_INVOICE","description":"Fatura eletrónica obrigatória"}],
                packs=[{"name":"360 Casa (opcional)","monthlyCostEur":4.90,"mandatory":False,"description":"Serviço opcional Galp"}],
                indexed={"alpha":1.0,"adderEurKwh":0.0191,"lossesPercent":15.0,
                         "tarVazioEurKwh":tar["vazio"],"tarForaVazioEurKwh":tar["fora"] if cycle!="SIMPLES" else tar["simples"],
                         "regulationEurKwh":0.0,"socialTariffFinancingEurKwh":0.0020666,"omieReferenceEurMwh":None,
                         "formulaText":"(OMIE 15min + Ci 0,0191) × (1+perdas ERSE) + TAR; perdas médias 15% (estimativa)"},
                provenance=prov("Galp — tabela oficial Plano Flexível",GALP_FLEX,"2026-10-01",
                                f"TAR de {tar['source']}; Ci revisto trimestralmente")))
    return out,{"source":"Galp","url":GALP_FLEX,"offers":len(out)}

def collect_coopernico(tar):
    if not tar: raise RuntimeError("Coopérnico: TAR não parseável")
    data,_=fetch(COOP_FAQ); text=html.unescape(re.sub(r"<[^>]+>"," ",data.decode("utf-8",errors="replace")))
    text=re.sub(r"\s+"," ",text)
    k=re.search(r"k\s*[–-]\s*Margem da Coopérnico \(0,009",text)
    table={}
    for p in POWERS:
        m=re.search(re.escape(f"{p:.2f}".replace(".",","))+r"\s*(?:kVA)?\s*\|?\s*(\d,\d{4})",text)
        if m: table[p]=num(m.group(1))
    if not k or len(table)<6: raise RuntimeError(f"Coopérnico: k={bool(k)} potências={len(table)}")
    out=[]
    for power,fixed in table.items():
        for cycle in ("SIMPLES","BI_HORARIO"):
            out.append(offer(id=f"coopernico-unico-{power}-{cycle.lower()}",supplier="Coopérnico",name="COOPÉRNICO ÚNICO",
                type="INDEXED_QUARTER_HOURLY",powerKva=power,cycle=cycle,fixedTermPerDay=fixed,
                conditions=[{"kind":"GREEN","description":"100% renovável; adesão como cooperante pode aplicar-se"}],
                indexed={"alpha":1.0,"adderEurKwh":0.009,"lossesPercent":15.0,
                         "tarVazioEurKwh":tar["vazio"],"tarForaVazioEurKwh":tar["fora"] if cycle!="SIMPLES" else tar["simples"],
                         "regulationEurKwh":0.009,"socialTariffFinancingEurKwh":0.0020666,"omieReferenceEurMwh":None,
                         "formulaText":"OMIE × (1+FP 15%) + k 0,009 + (CR+CS) + TSE + TAR; CR/CS indicativos"},
                provenance=prov("Coopérnico — FAQ oficial",COOP_FAQ,"","CGS mensal indicativo; confirmar na ficha")))
    return out,{"source":"Coopérnico","url":COOP_FAQ,"offers":len(out)}

def collect_repsol(tar):
    if not tar: raise RuntimeError("Repsol: TAR não parseável")
    text=pdf_text(fetch(REPSOL_LEVE)[0])
    fa=re.search(r"FA\s*=\s*Fator de adequação.*?1,03",text,re.S)
    q=re.search(r"QTarifa\s*=\s*(0,\d+)",text)
    table=power_table(text)
    if not fa or not q or len(table)<6: raise RuntimeError(f"Repsol: FA={bool(fa)} Q={bool(q)} potências={len(table)}")
    out=[]
    for power,fixed in table.items():
        for cycle in ("SIMPLES","BI_HORARIO"):
            out.append(offer(id=f"repsol-leve-sem-mais-{power}-{cycle.lower()}",supplier="Repsol",name="Leve Sem Mais",
                type="INDEXED_QUARTER_HOURLY",powerKva=power,cycle=cycle,fixedTermPerDay=fixed,
                indexed={"alpha":1.03,"adderEurKwh":num(q.group(1)),"lossesPercent":15.0,
                         "tarVazioEurKwh":tar["vazio"],"tarForaVazioEurKwh":tar["fora"] if cycle!="SIMPLES" else tar["simples"],
                         "regulationEurKwh":0.0,"socialTariffFinancingEurKwh":0.0020666,"omieReferenceEurMwh":None,
                         "formulaText":"OMIE 15min × (1+perdas) × FA 1,03 + QTarifa + FinTarifaSocial + TAR; perdas médias 15%"},
                provenance=prov("Repsol — condições particulares oficiais",REPSOL_LEVE,"2026-06-03","")))
    return out,{"source":"Repsol","url":REPSOL_LEVE,"offers":len(out)}

def dedupe(offers):
    seen={}; 
    for o in offers: seen[o["id"]]=o
    return list(seen.values())

def main():
    ap=argparse.ArgumentParser(); ap.add_argument("--out",default="catalog.json")
    ap.add_argument("--report",default="collect-report.json"); ap.add_argument("--skip-erse",action="store_true")
    a=ap.parse_args(); offers=[]; report={"generatedAt":now(),"sources":[],"failures":[]}
    jobs=[]
    if not a.skip_erse: jobs.append(("ERSE",collect_erse))
    tar=None
    try: tar=tar_defaults()
    except Exception as e: report["failures"].append({"source":"TAR","error":str(e)})
    jobs += [("Galp",lambda:collect_galp(tar)),("Coopérnico",lambda:collect_coopernico(tar)),
             ("Repsol",lambda:collect_repsol(tar))]
    for name,fn in jobs:
        try:
            got,info=fn(); offers+=got; report["sources"].append(info)
        except Exception as e:
            report["failures"].append({"source":name,"error":str(e)})
    try: report["omie"]=collect_omie()
    except Exception as e: report["failures"].append({"source":"OMIE","error":str(e)})
    offers=dedupe(offers)
    if not offers:
        print("Sem ofertas coletadas",file=sys.stderr); return 1
    version=datetime.date.today().isoformat()+"-"+hashlib.sha256(
        json.dumps([o["id"] for o in offers],sort_keys=True).encode()).hexdigest()[:8]
    catalog={"schemaVersion":1,"catalogVersion":version,"generatedAt":now(),
      "provenance":prov("Coletores LuzCerta — fontes públicas originais","https://simuladorprecos.erse.pt",
                        datetime.date.today().isoformat(),"ERSE/OMIE/comercializadores; sem bases de terceiros"),
      "offers":offers}
    def prune(x):
        if isinstance(x,dict): return {k:prune(v) for k,v in x.items() if v not in ("",[],0.0,None)}
        if isinstance(x,list): return [prune(v) for v in x]
        return x
    with open(a.out,"w",encoding="utf-8") as f: json.dump(prune(catalog),f,ensure_ascii=False,separators=(",",":"))
    report["offers"]=len(offers); report["suppliers"]=sorted({o["supplier"] for o in offers})
    report["indexed"]=sum(o["type"]!="FIXED" for o in offers)
    with open(a.report,"w",encoding="utf-8") as f: json.dump(report,f,ensure_ascii=False,indent=1)
    print(json.dumps(report,ensure_ascii=False,indent=1)); return 0
if __name__=="__main__": raise SystemExit(main())
