package com.coffeesoftware.vta;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CodeCheckTests {

    private static final String SOURCE = """
            ===== FILE: src/main/java/Demo.java =====
            @Configuration
            class GraphConfiguration {

                @Bean
                GraphAgent graphAgent(ChatClient.Builder builder) {
                    return GraphAgent.builder()
                            .chatClient(builder.build())
                            .build();
                }
            }
            """;

    @Test
    void codeQuotedFromTheRepositoryPassesEvenWhenReindented() {
        var article = """
                Here is the graph:

                ```java
                import org.example.GraphAgent;

                @Bean
                GraphAgent graphAgent(ChatClient.Builder builder) {
                  return GraphAgent.builder().chatClient(builder.build()).build();
                }
                ```
                """;
        // the reflowed return statement is one line in the article but three in the source; whitespace is
        // normalized so it still matches
        assertThat(CodeCheck.unverified(article, SOURCE)).isEmpty();
    }

    @Test
    void inventedCodeIsCaught() {
        var article = """
                ```java
                @Bean
                ApplicationRunner pgVectorInitialization(VectorStore vectorStore, DogRepository repository) {
                    return args -> repository.findAll().forEach(dog -> vectorStore.add(List.of(new Document(dog.name()))));
                }
                ```
                """;
        assertThat(CodeCheck.unverified(article, SOURCE)).hasSize(1);
    }

    @Test
    void commandsAndOutputAreNotExpectedToBeInTheRepository() {
        var article = "```bash\ndocker compose up -d\n```\n\n```\ncurl http://localhost:8080/dogs\n```\n";
        assertThat(CodeCheck.unverified(article, SOURCE)).isEmpty();
    }

    @Test
    void unverifiedBlocksCanBeRemoved() {
        var article = "Intro.\n\n```java\nmadeUp();\nalsoMadeUp();\n```\n\nOutro.\n";
        var bad = CodeCheck.unverified(article, SOURCE);
        assertThat(CodeCheck.without(article, bad)).isEqualTo("Intro.\n\nOutro.\n");
    }

}
