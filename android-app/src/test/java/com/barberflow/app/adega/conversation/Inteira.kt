package com.barberflow.app.adega.conversation
import com.barberflow.app.adega.domain.*
import com.barberflow.app.messaging.MediaKind
fun main(){ val cat=Loja.cat(listOf("Vinho Chileno" to "vi","Batata chips" to "pe","Vela" to "ou")).let{it.copy(categories=it.categories+listOf(Category("vi","Vinhos",4),Category("pe","Petiscos",5),Category("ou","Diversos",6))).let{c->val nome=c.products.associate{it.id to it.name}; val visto=mutableSetOf<String>(); c.copy(variants=c.variants.mapNotNull{v->val n=nome[v.productId].orEmpty(); val l=when{n=="Carvão"->"Saco 3 kg";n.startsWith("Gelo")->"Pacote 5 kg";n=="Vinho Chileno"->"Garrafa 750 ml";n=="Batata chips"->"Pacote 100 g";n=="Vela"->"Unidade";else->null}; if(l==null)v else if(visto.add(v.productId))v.copy(label=l) else null})}}
 fun lucas()=Loja.fx.confirmedCustomer().let{it.copy(name="Lucas")}
 val f=OrderReplyFormatter(true, cat)
 fun fala(titulo:String,novo:Boolean,vararg xs:String,c0:OrderTurnContext?=null){ println("@@$titulo"); val c=(c0?:Loja.ctx(cat,new=novo)).let{if(novo)it else it.copy(customer=lucas())}; var s=OrderConversationState(orderKey="k"); val m=Loja.m(); var cc=c
  for(t in xs){ println("##C $t"); val inp=if(t=="[áudio]")OrderInput(t,MediaKind.AUDIO) else OrderInput(t)
   when(val d=m.handle(s,inp,cc)){ is OrderDecision.Reply->{println("##R");println(d.reply?.let{f.format(it)}?:"");s=d.next}
    is OrderDecision.PlaceOrder->{println("##R");println("[pedido vai para a loja]");s=d.state} }
   if(s.step==OrderStep.ASK_AGE_18) cc=cc.copy(customer=lucas().copy(age18ConfirmedAt=null)); if(s.step!=OrderStep.ASK_NAME&&s.step!=OrderStep.ASK_AGE_18) cc=cc.copy(customer=lucas()) } }
 fun mostra(t:String,r:OrderReply){println("@@$t");println("##R");println(f.format(r))}
 fala("Cliente novo, do oi ao resumo",true,"oi","Lucas","1","1","1","1","10","6","carvão","1","1","1","1","Rua das Flores 120, portão azul","3","1")
 mostra("Pedido confirmado",OrderReply.OrderConfirmed(27,"Lucas",listOf(CartLine("p0","v0",Temperature.COLD,2,550L,"Skol","Lata 350 ml",isAlcoholic=true),CartLine("p13","v13",Temperature.NONE,1,500L,"Carvão","Saco 3 kg")),2100L,PaymentMethod.CASH,"Rua das Flores 120, portão azul","30 a 45 min",cashChangeForCents=10000L))
 mostra("Loja fechada",OrderReply.StoreClosed("Seg a sáb, 10h às 23h"))
 fala("Cumprimentos e obrigado",false,"oi","opa","valeu")
 fala("Busca por nome",false,"opa, tem skol?","1","voltar","vinho","1","1","fechar pedido")
 fala("Erros e áudio",false,"oi","banana azul","[áudio]","1","99")
 fala("Status, atendente e apagar",false,"oi","3","apagar","2","4")
}
