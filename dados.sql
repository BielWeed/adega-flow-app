-- Dados inventados. Uma adega pequena com cardapio, bairro, clientes e pedidos em cada situacao.
BEGIN;
INSERT INTO categories(id,name,sortOrder,active) VALUES('ens-c1','Cervejas Ensaio',900,1),('ens-c2','Vinhos Ensaio',901,1);
INSERT INTO products(id,categoryId,name,description,isCombo,isAlcoholic,temperatureApplies,inStock,active,sortOrder) VALUES
 ('ens-p1','ens-c1','Cerveja Ensaio','',0,1,1,1,1,0),('ens-p3','ens-c1','Cerveja so natural','',0,1,1,1,1,1),('ens-p4','ens-c1','Cerveja sem gelada','',0,1,1,1,1,2),('ens-p5','ens-c1','Cerveja toda em falta','',0,1,1,1,1,3),('ens-p6','ens-c1','Cerveja de tres embalagens','',0,1,1,1,1,4),('ens-p2','ens-c2','Vinho Ensaio','Tinto',0,1,0,1,1,0);
INSERT INTO product_variants(id,productId,label,naturalPriceCents,coldPriceCents,naturalInStock,coldInStock,hasReturnableDeposit,depositPriceCents,active,sortOrder,stockCount,stockSetAt) VALUES
 ('ens-v4','ens-p3','Lata 350 ml',450,500,1,0,0,0,1,0,NULL,NULL),('ens-v5','ens-p4','Lata 350 ml',450,500,0,1,0,0,1,0,NULL,NULL),('ens-v6','ens-p5','Lata 350 ml',450,500,0,0,0,0,1,0,NULL,NULL),('ens-v7','ens-p6','Lata 350 ml',450,500,1,0,0,0,1,0,3,NULL),('ens-v8','ens-p6','Garrafa 600 ml',900,1000,0,1,0,0,1,1,1,NULL),('ens-v9','ens-p6','Fardo com 12 latas de 350 ml',4500,5000,0,0,0,0,1,2,NULL,NULL),
 ('ens-v1','ens-p1','Lata 350 ml',450,500,1,1,0,0,1,0,24,NULL),('ens-v2','ens-p1','Garrafa 600 ml',900,1000,1,1,1,300,1,1,NULL,NULL),('ens-v3','ens-p2','Garrafa 750 ml',4990,NULL,1,1,0,0,1,0,6,NULL);
INSERT INTO neighborhoods(id,name,deliveryFeeCents,sortOrder,active,isPickup) VALUES('ens-n1','Bairro Ensaio',700,900,1,0),('ens-n2','Retirar na loja',0,901,1,1),('ens-n3','Buscar na adega',0,902,1,0),('ens-n4','Retirar no deposito',0,903,1,0);
INSERT INTO clients(id,name,phone,nameConfirmed,savedAddress,createdAt,lastOrderAt) VALUES
 ('ens-k1','Ana Paula','34999990000',1,'Rua Inventada, 10',AGORA-86400000,AGORA-3600000),('ens-k2','Marcos Silva','34999990001',1,NULL,AGORA-86400000,AGORA-7200000);
INSERT INTO orders(id,orderNumber,clientId,status,subtotalCents,depositTotalCents,deliveryFeeCents,totalCents,paymentMethod,pixPrepayRequired,neighborhoodId,neighborhoodName,deliveryAddress,deliveryReference,hasLocationPin,customerNameSnapshot,customerPhoneSnapshot,isNewCustomer,containsAlcohol,needsBottleExchange,estimatedDeliveryLabel,createdAt,acceptedAt,dispatchedAt,deliveredAt) VALUES
 ('ens-o1',9001,'ens-k1','NEW',122750,0,700,123450,'PIX',0,'ens-n1','Bairro Ensaio','Rua Inventada, 10','',0,'Ana Paula','34999990000',1,1,0,'40 a 60 min',AGORA-600000,NULL,NULL,NULL),
 ('ens-o2',9002,'ens-k2','ACCEPTED',146090,0,700,146790,'CARD',0,'ens-n1','Bairro Ensaio','Rua Inventada, 20','',0,'Marcos Silva','34999990001',0,1,0,'40 a 60 min',AGORA-900000,AGORA-800000,NULL,NULL),
 ('ens-o3',9003,'ens-k1','DELIVERED',500,0,700,1200,'CASH',0,'ens-n1','Bairro Ensaio','Rua Inventada, 10','',0,'Ana Paula','34999990000',0,1,0,'40 a 60 min',AGORA-3600000,AGORA-3500000,AGORA-3400000,AGORA-3300000),
 ('ens-o4',9004,'ens-k2','OUT_FOR_DELIVERY',500,0,0,500,'CARD',0,'ens-n2','Retirar na loja','Retirada na loja','',0,'Julia Retira','34999990002',0,1,0,'40 a 60 min',AGORA-1200000,AGORA-1100000,AGORA-1000000,NULL),
 ('ens-o5',9005,'ens-k2','ACCEPTED',500,0,0,500,'PIX',0,'ens-n2','Retirar na loja','Retirada na loja','',0,'Pedro Retira','34999990003',0,1,0,'40 a 60 min',AGORA-1200000,AGORA-1100000,NULL,NULL);
INSERT INTO order_items(id,orderId,productId,variantId,productNameSnapshot,variantLabelSnapshot,temperature,quantity,unitPriceCents,lineTotalCents,isAlcoholicSnapshot,hasReturnableDepositSnapshot,depositUnitCentsSnapshot,depositLineTotalCents) VALUES
 ('ens-i1','ens-o1','ens-p1','ens-v1','Cerveja Ensaio','Lata 350 ml','COLD',2,61375,122750,1,0,0,0),('ens-i2','ens-o2','ens-p2','ens-v3','Vinho Ensaio','Garrafa 750 ml','NONE',1,146090,146090,1,0,0,0),('ens-i4','ens-o4','ens-p1','ens-v1','Cerveja Ensaio','Lata 350 ml','COLD',1,500,500,1,0,0,0),('ens-i5','ens-o5','ens-p1','ens-v1','Cerveja Ensaio','Lata 350 ml','COLD',1,500,500,1,0,0,0),('ens-i3','ens-o3','ens-p1','ens-v1','Cerveja Ensaio','Lata 350 ml','COLD',1,500,500,1,0,0,0);
COMMIT;
PRAGMA wal_checkpoint(TRUNCATE);
