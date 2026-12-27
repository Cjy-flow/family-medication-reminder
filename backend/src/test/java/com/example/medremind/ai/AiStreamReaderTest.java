package com.example.medremind.ai;

import com.example.medremind.exception.BusinessException;
import com.example.medremind.service.LocalReplySpeech;
import com.example.medremind.service.ReplyMp3Service;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.BufferedReader;
import java.io.StringReader;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

class AiStreamReaderTest {
    @Test void externalNeedsEndMarkerAndPreservesChinese() throws Exception {
        String event = "data: {\"choices\":[{\"delta\":{\"content\":\"库存\"}}]}\r\n\r\n";
        var chunks = new ArrayList<String>();
        var reader = new BufferedReader(new StringReader(event + event + "data: [DONE]\n\n"));
        assertEquals("库存库存",AiStreamReader.decode(reader,false,chunks::add));
        assertEquals(2,chunks.size());
        assertThrows(AiProvider.Unavailable.class,()->AiStreamReader.decode(
            new BufferedReader(new StringReader(event)),false,chunks::add));
        assertThrows(AiProvider.Unavailable.class,()->AiStreamReader.decode(
            new BufferedReader(new StringReader(event + "data: {\"choices\":[{\"finish_reason\":\"length\"}]}\n\ndata: [DONE]\n\n")),false,chunks::add));
    }

    @Test void ollamaRequiresDone() throws Exception {
        String line = "{\"message\":{\"content\":\"库存\"}}\n";
        assertEquals("库存",AiStreamReader.decode(new BufferedReader(new StringReader(line+"{\"done\":true}\n")),true,c->{}));
        assertThrows(AiProvider.Unavailable.class,()->AiStreamReader.decode(new BufferedReader(new StringReader(line)),true,c->{}));
    }

    @Test @EnabledIfEnvironmentVariable(named="TEST_MP3",matches="true")
    void localVoiceProducesDecodableSingleUseMp3() throws Exception {
        String encoder=System.getenv("AI_LOCAL_MP3_EXECUTABLE");
        var speech = new ReplyMp3Service(new LocalReplySpeech(System.getenv("AI_LOCAL_TTS_EXECUTABLE")),encoder);
        String id=speech.create("user-a","你好，欢迎使用家庭用药助手。");
        assertThrows(BusinessException.class,()->speech.take("user-b",id));
        byte[] data=speech.take("user-a",id);
        assertThrows(BusinessException.class,()->speech.take("user-a",id));
        var decoder = new ProcessBuilder(encoder,"-loglevel","error","-i","pipe:0","-f","s16le","pipe:1")
            .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try(var out=decoder.getOutputStream()){ out.write(data); }
        int length=decoder.getInputStream().readAllBytes().length;
        assertEquals(0,decoder.waitFor());
        assertTrue(length>24000);
    }
}
