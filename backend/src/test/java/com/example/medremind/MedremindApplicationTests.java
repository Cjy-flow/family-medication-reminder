package com.example.medremind;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:testdb", "spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop"})
class MedremindApplicationTests { @Test void contextLoads() { } }
