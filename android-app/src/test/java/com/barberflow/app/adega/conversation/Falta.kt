package com.barberflow.app.adega.conversation
import com.barberflow.app.adega.domain.*
object Falta { @JvmStatic fun main(a:Array<String>){
 val extra=listOf("Suco de laranja" to "re","Guaraná Antarctica" to "re","Fanta Laranja" to "re","Red Bull" to "re","Monster Mango" to "re","Vinho tinto suave" to "de","Vodka Smirnoff" to "de","Gin Tanqueray" to "de","Heineken Zero" to "ce","Skol Beats Senses" to "ce","Batata Ruffles queijo" to "ge","Gelo de coco" to "ge","Água sem gás" to "re","Cigarro Marlboro" to "ge","Corona" to "ce")
 val cat=Loja.cat(extra); val f=OrderReplyFormatter(true,cat)
 val g=linkedMapOf(
 "FALTA_SABOR" to listOf("tem suco de maracujá?","suco de uva","fanta uva","tem fanta maracujá","guaraná jesus","guaraná kuat","monster melancia","skol beats gt","vinho branco seco","vinho rosé","gelo de maracujá","gelo de melancia","batata ruffles cebola","água de coco","água com gás","tem coca zero?","coca cola cherry","red bull melancia","brahma duplo malte","brahma zero","skol puro malte","original zero","budweiser zero"),
 "FALTA_MARCA" to listOf("vodka absolut","tem vodka orloff?","gin beefeater","whisky black label","whisky jack daniels","cachaça velho barreiro","cigarro hollywood","tem amstel?","tem eisenbahn","itaipava","corote","tem pepsi","sprite","batata pringles","energético baly","cerveja amstel","cerveja eisenbahn","refrigerante dolly","tem spaten"),
 "ELOGIO" to listOf("a heineken estava ótima","adorei a skol","essa brahma é boa demais","que delícia de suco de laranja","a coca veio bem gelada, parabéns","amei o gelo de coco","o vinho tinto suave é maravilhoso","heineken top demais","muito boa a corona","gostei da vodka smirnoff","a skol chegou rapidinho, valeu","melhor heineken da cidade"),
 "DIGITACAO" to listOf("heinekem","budwaiser","skoll","guarana antartica","suco de laranga","smirnof","tanquerai","coca cola","marlboru","rufles queijo","estela artois","brama"))
 for((k,l) in g){ println("== $k"); for((n,s0) in listOf("INICIO" to OrderConversationState(step=OrderStep.START,orderKey="k"),"MENU" to Loja.vai(Loja.ctx(cat),"oi"),"CARRINHO" to Loja.vai(Loja.ctx(cat),"oi","skol","1","1").let{it})) { if(n=="CARRINHO"&&s0.step!=OrderStep.CART)println("   (passo $n = ${s0.step})")
   for(t in l){ val d=Loja.m().handle(s0,OrderInput(t),Loja.ctx(cat)) as OrderDecision.Reply; val x=f.format(d.reply!!).lines().filter{it.isNotBlank()}; println("  $n | $t => ${x.take(3).joinToString(" / "){it.take(62)}}") } } }
}}
