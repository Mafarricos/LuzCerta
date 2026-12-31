#!/usr/bin/env python3
"""Curadoria LuzCerta: validate|diff|review catálogo JSON schema v1.
Rejeita automaticamente dados duvidosos; review gera fila de revisão manual."""
import json,sys,datetime
POWERS={1.15,2.3,3.45,4.6,5.75,6.9,10.35,13.8,17.25,20.7}
def load(p):
 with open(p,encoding='utf-8') as f:return json.load(f)
def validate(c):
 e=[];w=[]
 if c.get('schemaVersion')!=1:e.append('catalog: schemaVersion != 1')
 for k in ('catalogVersion','generatedAt'):
  if not c.get(k):e.append(f'catalog: {k} em falta')
 if not c.get('provenance',{}).get('sourceName'):e.append('catalog: fonte em falta')
 offers=c.get('offers') or []
 if not offers:e.append('catalog: sem ofertas')
 seen=set()
 for o in offers:
  i=o.get('id','?')
  if i in seen:e.append(f'{i}: id duplicado')
  seen.add(i)
  if not o.get('supplier') or not o.get('name'):e.append(f'{i}: identidade incompleta')
  if o.get('powerKva') not in POWERS:e.append(f'{i}: potência inválida')
  if not (0<=o.get('fixedTermPerDay',-1)<=4):e.append(f'{i}: termo fixo implausível')
  p=o.get('provenance') or {}
  if not p.get('sourceName') or not str(p.get('sourceUrl','')).startswith('https://'):e.append(f'{i}: proveniência HTTPS em falta')
  if not p.get('updatedAt'):w.append(f'{i}: updatedAt em falta')
  if o.get('validTo') and o['validTo'][:10]<datetime.date.today().isoformat():e.append(f'{i}: expirada')
  t=o.get('type')
  if t=='FIXED':
   if not (0<o.get('priceForaVazio',0)<=.8 and 0<=o.get('priceVazio',0)<=.8):e.append(f'{i}: preço fixo implausível')
  elif t in ('INDEXED_AVERAGE','INDEXED_QUARTER_HOURLY'):
   f=o.get('indexed') or {}
   if not (0<f.get('alpha',0)<=3):e.append(f'{i}: alpha implausível')
   if not (-.2<=f.get('adderEurKwh',0)<=.5):e.append(f'{i}: adder implausível')
   if not f.get('formulaText'):w.append(f'{i}: formulaText em falta')
  else:e.append(f'{i}: type inválido')
 return e,w
def diff(a,b):
 A={o['id']:o for o in a.get('offers',[])};B={o['id']:o for o in b.get('offers',[])}
 return {'added':sorted(B.keys()-A.keys()),'removed':sorted(A.keys()-B.keys()),
 'changed':sorted(k for k in A.keys()&B.keys() if A[k]!=B[k]),
 'unchanged':sum(A[k]==B[k] for k in A.keys()&B.keys())}
def main():
 if len(sys.argv)<3:print(__doc__);return 2
 cmd=sys.argv[1]
 if cmd=='validate':
  e,w=validate(load(sys.argv[2]));print('\n'.join(['ERROR '+x for x in e]+['WARN '+x for x in w]) or 'OK');return 1 if e else 0
 if cmd=='diff':print(json.dumps(diff(load(sys.argv[2]),load(sys.argv[3])),ensure_ascii=False,indent=2));return 0
 if cmd=='review':
  c=load(sys.argv[2]);e,w=validate(c)
  print('# Fila de revisão manual\n')
  for o in c.get('offers',[]):
   p=o.get('provenance',{})
   print(f"- [ ] {o.get('id')} {o.get('supplier')} {o.get('name')} | {o.get('type')} | fonte {p.get('sourceUrl')} | atualizado {p.get('updatedAt','?')} | condições {len(o.get('conditions',[]))} promoções {len(o.get('promotions',[]))} packs {len(o.get('packs',[]))}")
  print('\n## Erros (rejeição automática)');print('\n'.join(e) or 'nenhum')
  print('\n## Avisos');print('\n'.join(w) or 'nenhum');return 1 if e else 0
 print(__doc__);return 2
if __name__=='__main__':raise SystemExit(main())
