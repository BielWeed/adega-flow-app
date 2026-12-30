package com.barberflow.app.adega.conversation
import com.barberflow.app.adega.domain.*
internal object Loja { val fx=AdegaTestFixture
  val cats=listOf(Category("ce","Cervejas",0),Category("de","Destilados",1),Category("re","Refrigerantes e Águas",2),Category("ge","Gelo e Carvão",3))
  val nomes=listOf("Skol" to "ce","Brahma" to "ce","Heineken" to "ce","Stella Artois" to "ce","Budweiser" to "ce","Original" to "ce","Sol" to "ce","Itaipava sem álcool" to "ce","Whisky Red Label" to "de","Cachaça 51" to "de","Coca-Cola" to "re","Água tônica" to "re","Gelo filtrado" to "ge","Carvão" to "ge")
  fun cat(extra:List<Pair<String,String>> = emptyList()):CatalogSnapshot{ val n=nomes+extra
    return CatalogSnapshot(cats,n.mapIndexed{i,(a,c)->Product("p$i",c,a,isAlcoholic=c=="ce"||c=="de",temperatureApplies=c=="ce",sortOrder=i)},n.indices.flatMap{i->listOf(ProductVariant("v$i","p$i","Lata 350 ml",500L,if(n[i].second=="ce")550L else null,sortOrder=0),ProductVariant("w$i","p$i","Fardo com 12",5400L,if(n[i].second=="ce")5900L else null,sortOrder=1))}) }
  fun m():OrderStateMachine{var k=0;return OrderStateMachine{"k${++k}"}}
  fun ctx(c:CatalogSnapshot=cat(),new:Boolean=false,age:Boolean=false)=fx.context(catalog=c,customer=if(new)fx.newCustomer() else if(age) fx.confirmedCustomer().copy(age18ConfirmedAt=null) else fx.confirmedCustomer()).copy(answersReview=true)
  fun vai(c:OrderTurnContext,vararg xs:String):OrderConversationState{ var s=OrderConversationState(step=OrderStep.START,orderKey="k");val m=m();for(x in xs){s=(m.handle(s,OrderInput(x),c) as OrderDecision.Reply).next};return s}
  val passos:List<Triple<String,OrderConversationState,OrderTurnContext>> by lazy{ val c=ctx(); val n=ctx(new=true); val a=ctx(age=true)
    val fim=arrayOf("oi","skol","1","3","1","1","Rua das Flores 120")
    val l=mutableListOf(Triple("START",OrderConversationState(orderKey="k"),c),Triple("NOME",vai(n,"x"),n),Triple("IDADE",vai(a,"x"),a),
     Triple("MENU",vai(c,"x"),c),Triple("CATEG",vai(c,"x","1"),c),Triple("PRODUTO",vai(c,"x","1","1"),c),Triple("OPCAO",vai(c,"x","skol"),c),
     Triple("QTD",vai(c,"x","skol","1"),c),Triple("CARRINHO",vai(c,"x","skol","3","1"),c),Triple("BAIRRO",vai(c,"x","skol","3","1","1"),c),
     Triple("ENDERECO",vai(c,"x","skol","3","1","1","1"),c),Triple("PAGTO",vai(c,"x","skol","3","1","1","1","Rua das Flores 120"),c),
     Triple("TROCO",vai(c,"x","skol","3","1","1","1","Rua das Flores 120","2"),c),Triple("RESUMO",vai(c,"x","skol","3","1","1","1","Rua das Flores 120","1"),c),
     Triple("APAGAR",vai(c,"x","apagar"),c)); l+=Triple("PRONTO",l.first{it.first=="RESUMO"}.second.copy(step=OrderStep.COMPLETE,cart=emptyList()),c)
    val r=l.first{it.first=="CARRINHO"}; l+=Triple("PARADA",r.second,c.copy(timedOut=true)); l }
  fun classe(r:OrderReply?):String=when(r){null->"MUDO";is OrderReply.WithSearchNotice->"BUSCA:"+r.notice.toString().substringAfterLast('.').substringBefore('@').take(45)+">"+classe(r.inner);is OrderReply.WithOpenOrderNotice->classe(r.inner);else->r::class.simpleName!!}
  fun um(p:Triple<String,OrderConversationState,OrderTurnContext>,t:String):String{ val d=m().handle(p.second,OrderInput(t),p.third); if(d !is OrderDecision.Reply)return "!!FECHA_PEDIDO"; val n=d.next;val s=p.second
    val e=mutableListOf<String>(); if(p.first!="PARADA"&&n.cart!=s.cart)e+="CARRINHO";if(n.address!=s.address)e+="ENDERECO=${n.address}";d.effects.filterNot{it is OrderEffect.MarkLgpdNoticeShown}.forEach{e+=it.toString()}
    return n.step.name+" "+classe(d.reply)+(if(d.unrecognizedInput)" NAO_ENTENDI" else "")+(if(e.isEmpty())"" else " !!"+e) } }
fun main(a:Array<String>){ val c=SmallTalkCases; val g=mapOf("CUMPR" to c.GREETINGS,"TEMALG" to c.PRESENCE,"OBRIG" to c.THANKS,"TCHAU" to c.GOODBYES)
  for(p in Loja.passos){ check(p.first=="START"||p.second.step!=OrderStep.START){p.first}; println("== ${p.first} (${p.second.step})"); for((k,l) in g) l.groupBy{Loja.um(p,it)}.forEach{(r,x)->println("  $k ${x.size}/${l.size} $r  <- ${x.take(4)}")} }
  println("== 3 vezes no MENU"); for(t in listOf("opa","oi")){var s=Loja.vai(Loja.ctx(),"x");val m=Loja.m();repeat(5){val d=m.handle(s,OrderInput(t),Loja.ctx()) as OrderDecision.Reply;print("  $t->${d.next.step} ");s=d.next};println()}
  println("== COM PEDIDO"); for(ps in listOf("MENU","CATEG","PRODUTO","OPCAO","CARRINHO","START")){val p=Loja.passos.first{it.first==ps};val x=c.WITH_ORDER.filter{(t,e)->Loja.um(p,t)!=Loja.um(p,e)};println("  $ps diferentes ${x.size}/${c.WITH_ORDER.size}");x.take(8).forEach{println("     ${it.first} -> ${Loja.um(p,it.first)} | esperado ${Loja.um(p,it.second)}")}}
  println("== NOMES"); val n=Loja.passos.first{it.first=="NOME"}; c.PEOPLE.forEach{print("$it:${Loja.um(n,it)} ; ")}; println()
  println("== CADASTRO"); for((p,t) in c.PRODUCTS_LIKE_GREETINGS){val cx=Loja.ctx(Loja.cat(listOf(p to "ce")));println("  [$p] $t -> ${Loja.um(Triple("MENU",Loja.vai(cx,"x"),cx),t)}")} }
