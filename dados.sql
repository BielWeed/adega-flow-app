-- Dados inventados. Uma adega pequena com cardapio, bairro, clientes e pedidos em cada situacao.
BEGIN;
INSERT INTO categories(id,name,sortOrder,active) VALUES('ens-c1','Cervejas Ensaio',900,1),('ens-c2','Vinhos Ensaio',901,1);
INSERT INTO products(id,categoryId,name,description,isCombo,isAlcoholic,temperatureApplies,inStock,active,sortOrder) VALUES
 ('ens-p1','ens-c1','Cerveja Ensaio','',0,1,1,1,1,0),('ens-p2','ens-c2','Vinho Ensaio','Tinto',0,1,0,1,1,0);
INSERT INTO product_variants(id,productId,label,naturalPriceCents,coldPriceCents,naturalInStock,coldInStock,hasReturnableDeposit,depositPriceCents,active,sortOrder,stockCount,stockSetAt) VALUES
 ('ens-v1','ens-p1','Lata 350 ml',450,500,1,1,0,0,1,0,24,NULL),('ens-v2','ens-p1','Garrafa 600 ml',900,1000,1,1,1,300,1,1,NULL,NULL),('ens-v3','ens-p2','Garrafa 750 ml',4990,NULL,1,1,0,0,1,0,6,NULL);
INSERT INTO neighborhoods(id,name,deliveryFeeCents,sortOrder,active,isPickup) VALUES('ens-n1','Bairro Ensaio',700,900,1,0),('ens-n2','Retirar na loja',0,901,1,1);
INSERT INTO clients(id,name,phone,nameConfirmed,savedAddress,createdAt,lastOrderAt) VALUES
 ('ens-k1','Ana Paula','34999990000',1,'Rua Inventada, 10',AGORA-86400000,AGORA-3600000),('ens-k2','Marcos Silva','34999990001',1,NULL,AGORA-86400000,AGORA-7200000);
INSERT INTO orders(id,orderNumber,clientId,status,subtotalCents,depositTotalCents,deliveryFeeCents,totalCents,paymentMethod,pixPrepayRequired,neighborhoodId,neighborhoodName,deliveryAddress,deliveryReference,hasLocationPin,customerNameSnapshot,customerPhoneSnapshot,isNewCustomer,containsAlcohol,needsBottleExchange,estimatedDeliveryLabel,createdAt,acceptedAt,dispatchedAt,deliveredAt) VALUES
 ('ens-o1',9001,'ens-k1','NEW',1000,0,700,1700,'PIX',0,'ens-n1','Bairro Ensaio','Rua Inventada, 10','',0,'Ana Paula','34999990000',1,1,0,'40 a 60 min',AGORA-600000,NULL,NULL,NULL),
 ('ens-o2',9002,'ens-k2','ACCEPTED',4990,0,700,5690,'CARD',0,'ens-n1','Bairro Ensaio','Rua Inventada, 20','',0,'Marcos Silva','34999990001',0,1,0,'40 a 60 min',AGORA-900000,AGORA-800000,NULL,NULL),
 ('ens-o3',9003,'ens-k1','DELIVERED',500,0,700,1200,'CASH',0,'ens-n1','Bairro Ensaio','Rua Inventada, 10','',0,'Ana Paula','34999990000',0,1,0,'40 a 60 min',AGORA-3600000,AGORA-3500000,AGORA-3400000,AGORA-3300000);
INSERT INTO order_items(id,orderId,productId,variantId,productNameSnapshot,variantLabelSnapshot,temperature,quantity,unitPriceCents,lineTotalCents,isAlcoholicSnapshot,hasReturnableDepositSnapshot,depositUnitCentsSnapshot,depositLineTotalCents) VALUES
 ('ens-i1','ens-o1','ens-p1','ens-v1','Cerveja Ensaio','Lata 350 ml','COLD',2,500,1000,1,0,0,0),('ens-i2','ens-o2','ens-p2','ens-v3','Vinho Ensaio','Garrafa 750 ml','NONE',1,4990,4990,1,0,0,0),('ens-i3','ens-o3','ens-p1','ens-v1','Cerveja Ensaio','Lata 350 ml','COLD',1,500,500,1,0,0,0);
INSERT INTO messaging_bindings(conversationId,displayLabel,clientId,paused,lastSeenAt,automationSince,lastProcessedAt,blocked) VALUES
 ('wa:ens-b1','Beatriz Ensaio',NULL,0,AGORA-300000,AGORA-300000,AGORA-300000,0),
 ('wa:ens-b2','Caio Ensaio',NULL,0,AGORA-600000,AGORA-600000,AGORA-600000,0),
 ('wa:ens-b3','Davi Ensaio',NULL,1,AGORA-900000,AGORA-900000,AGORA-900000,1),
 ('wa:ens-b4','Marcos Silva','ens-k2',0,AGORA-1200000,AGORA-1200000,AGORA-1200000,0);
COMMIT;
PRAGMA wal_checkpoint(TRUNCATE);
