package com.example.busbooking.observability;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.PatternLayout;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class LogbackMaskingTest {

    @Test
    void rendersMdcRequestIdAndMasksSensitiveMessageAndThrowableData() {
        var context = new LoggerContext();
        var mdcAdapter = new LogbackMDCAdapter();
        context.setMDCAdapter(mdcAdapter);
        Logger logger = context.getLogger(LogbackMaskingTest.class);

        var layout = new PatternLayout();
        layout.setContext(context);
        layout.getInstanceConverterMap().put("maskedMsg", MaskingMessageConverter::new);
        layout.getInstanceConverterMap().put("maskedEx", MaskingThrowableConverter::new);
        layout.setPattern("[requestId=%X{requestId:-none}] %logger{20} - %maskedMsg%n%maskedEx");
        layout.start();

        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiI0MiJ9.sigToken999";
        var cause = new IllegalStateException("Failed sending OTP 776655 to alice@example.com with Bearer " + jwt);

        mdcAdapter.put("requestId", "req-test-42");
        String rendered;
        try {
            var event = new LoggingEvent(
                    Logger.FQCN,
                    logger,
                    Level.ERROR,
                    "Auth failed password=MySecret99 email=bob@example.com otp=123456 token=" + jwt,
                    cause,
                    null);
            rendered = layout.doLayout(event);
        } finally {
            mdcAdapter.clear();
            layout.stop();
            context.stop();
        }

        assertThat(rendered)
                .contains("[requestId=req-test-42]")
                .contains("[REDACTED]")
                .contains("[REDACTED_EMAIL]")
                .doesNotContain("MySecret99", "alice@example.com", "bob@example.com", "123456", jwt, "sigToken999");
    }

    @Test
    void logbackSpringXmlConfiguresClassAttributeAndCorrelationPattern() throws Exception {
        Document document;
        try (InputStream stream = new ClassPathResource("logback-spring.xml").getInputStream()) {
            var factory = DocumentBuilderFactory.newInstance();
            document = factory.newDocumentBuilder().parse(stream);
        }

        NodeList rules = document.getElementsByTagName("conversionRule");
        assertThat(rules.getLength()).isEqualTo(2);

        Map<String, String> converterClassesByWord = new HashMap<>();
        for (int i = 0; i < rules.getLength(); i++) {
            Element rule = (Element) rules.item(i);
            assertThat(rule.hasAttribute("converterClass")).isFalse();
            converterClassesByWord.put(rule.getAttribute("conversionWord"), rule.getAttribute("class"));
        }

        assertThat(converterClassesByWord)
                .containsEntry("maskedMsg", MaskingMessageConverter.class.getName())
                .containsEntry("maskedEx", MaskingThrowableConverter.class.getName());

        NodeList patterns = document.getElementsByTagName("pattern");
        assertThat(patterns.getLength()).isEqualTo(1);
        String patternText = patterns.item(0).getTextContent();
        assertThat(patternText).contains("%X{requestId:-none}", "%maskedMsg", "%maskedEx");
    }
}
