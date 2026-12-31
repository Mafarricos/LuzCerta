import unittest, collect_catalog as c
def cond(**kw):
 d={"COD_Proposta":"1","NomeProposta":"Fixo DD","TxTModalidade":"DD","Segmento":"Dom","Fornecimento":"ELE","DuracaoContrato":"12","FiltroPrecosIndex_ELE":"N","FiltroNovosClientes":"S","DescontNovoCliente_c/IVA (€/ano)":"60"}
 d.update(kw);return d
def price(**kw):
 d={"COM":"EDPC","Pot_Cont":"6,90","COD_Proposta":"1","Contagem":"2","TF":"0,3000","TV|TVFV|TVP":"0,1800","TVV|TVC":"0,1000"}
 d.update(kw);return d
class T(unittest.TestCase):
 def test_erse(self):
  o,r=c.parse_erse([cond()],[price()],"https://x","2026-12-18")
  self.assertEqual(len(o),1);self.assertEqual(o[0]["supplier"],"EDP Comercial")
  self.assertEqual(o[0]["promotions"][0]["oneOffCreditEur"],60)
 def test_erse_indexed_flagged(self):
  o,_=c.parse_erse([cond(NomeProposta="Indexado",FiltroPrecosIndex_ELE="S")],[price(Contagem="1")],"https://x")
  self.assertTrue(o[0]["_erseIndexedEstimate"])
 def test_omie(self):
  txt="\n".join(f"2026;12;20;{i};{100+i};" for i in range(96))
  self.assertEqual(len(c.parse_omie(txt)),96)
 def test_num(self): self.assertEqual(c.num("0,0191"),0.0191)
if __name__=="__main__":unittest.main()
