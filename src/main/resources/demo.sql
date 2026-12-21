SET @seed_family=(SELECT COUNT(*)=0 FROM patient WHERE id=1);
INSERT IGNORE INTO account(id,phone,admin) VALUES
(10,'18800000000',true),(1,'18800000001',false),(2,'18800000002',false),
(3,'18800000003',false),(4,'18800000004',false);
INSERT IGNORE INTO patient(id,label,owner) VALUES (1,'示例甲',1),(2,'示例乙',2),(3,'示例丙',3),(4,'示例丁',4);
INSERT IGNORE INTO binding(account_id,patient_id) VALUES (1,1),(2,2),(3,3),(4,4);
INSERT IGNORE INTO binding(account_id,patient_id) SELECT 4,1 WHERE @seed_family;
INSERT IGNORE INTO department(id,name) VALUES(1,'心血管内科'),(2,'眼科'),(3,'儿科');
INSERT IGNORE INTO doctor(id,department_id,name) VALUES(1,1,'林医生'),(2,2,'周医生'),(3,3,'陈医生');
