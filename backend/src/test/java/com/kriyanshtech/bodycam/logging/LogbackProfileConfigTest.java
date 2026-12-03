package com.kriyanshtech.bodycam.logging;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LogbackProfileConfigTest {

    @Test
    void devAndLocalProfilesLogOnlyToConsoleAndProdProfileLogsToConsoleAndAsyncFile() throws Exception {
        Document document;
        try (InputStream stream = getClass().getClassLoader().getResourceAsStream("logback-spring.xml")) {
            assertThat(stream).isNotNull();
            document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(stream);
        }

        NodeList profileNodes = document.getElementsByTagName("springProfile");
        assertThat(profileNodes.getLength()).isEqualTo(2);

        List<String> devLocalAppenders = null;
        List<String> prodAppenders = null;

        for (int i = 0; i < profileNodes.getLength(); i++) {
            Element profileEl = (Element) profileNodes.item(i);
            String profileName = profileEl.getAttribute("name");
            Element rootEl = (Element) profileEl.getElementsByTagName("root").item(0);
            assertThat(rootEl).isNotNull();

            NodeList appenderRefs = rootEl.getElementsByTagName("appender-ref");
            List<String> refs = new ArrayList<>();
            for (int j = 0; j < appenderRefs.getLength(); j++) {
                refs.add(((Element) appenderRefs.item(j)).getAttribute("ref"));
            }

            if ("dev | local".equals(profileName)) {
                devLocalAppenders = refs;
            } else if ("!dev & !local".equals(profileName)) {
                prodAppenders = refs;
            }
        }

        assertThat(devLocalAppenders).containsExactly("CONSOLE");
        assertThat(prodAppenders).containsExactlyInAnyOrder("CONSOLE", "ASYNC_FILE");
    }
}
