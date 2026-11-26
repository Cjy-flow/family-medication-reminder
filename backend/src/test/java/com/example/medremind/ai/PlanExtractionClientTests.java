package com.example.medremind.ai;

import com.example.medremind.exception.BusinessException;
import com.fasterxml.jackson.databind.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class PlanExtractionClientTests {
    HttpServer server;
    final ObjectMapper json=new ObjectMapper();
    final AtomicReference<JsonNode> sent=new AtomicReference<>();
    AiProperties properties;
    @BeforeEach void start()throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/chat/completions",exchange->{
            sent.set(json.readTree(exchange.getRequestBody()));
            byte[] body=json.writeValueAsBytes(java.util.Map.of("choices",java.util.List.of(java.util.Map.of("message",java.util.Map.of("content","{\"originalText\":\"测试原文\",\"plans\":[{\"medicineName\":\"测试药品\",\"times\":[],\"durationDays\":null}]}")))));
            exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();
        });server.start();
        properties=new AiProperties();properties.setProvider("external");properties.getExternal().setApiKey("unit-test-placeholder");properties.getExternal().setBaseUrl("http://127.0.0.1:"+server.getAddress().getPort());properties.getExternal().setPath("/chat/completions");properties.getExternal().setModel("text-model");
    }
    @AfterEach void stop(){server.stop(0);}
    @Test void imageUsesConfiguredVisionModelAndImageContent() {
        var result=new PlanExtractionClient(properties,json,"vision-model").extract("药盒",new byte[]{1,2,3},"image/png");
        assertEquals("vision-model",sent.get().get("model").asText());
        assertEquals("image_url",sent.get().path("messages").path(1).path("content").path(1).path("type").asText());
        assertEquals("data:image/png;base64,AQID",sent.get().path("messages").path(1).path("content").path(1).path("image_url").path("url").asText());
        assertTrue(result.candidates().get(0).path("durationDays").isNull());assertTrue(result.candidates().get(0).path("times").isEmpty());
    }
    @Test void textKeepsOriginalAndDoesNotRequireVisionModel() {
        var result=new PlanExtractionClient(properties,json,"").extract("原始用药聊天记录",null,null);
        assertEquals("text-model",sent.get().get("model").asText());assertEquals("原始用药聊天记录",result.originalText());
        assertTrue(sent.get().path("messages").path(1).path("content").isTextual());
    }
    @Test void noVisionConfigurationDoesNotSendImageToTextModel() {
        assertThrows(BusinessException.class,()->new PlanExtractionClient(properties,json,"").extract("",new byte[]{1},"image/png"));assertNull(sent.get());
    }
}
