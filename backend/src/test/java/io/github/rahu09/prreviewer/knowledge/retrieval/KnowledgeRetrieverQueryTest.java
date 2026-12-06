package io.github.rahu09.prreviewer.knowledge.retrieval;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.rahu09.prreviewer.context.DiffParser;
import org.junit.jupiter.api.Test;

class KnowledgeRetrieverQueryTest {

	private static final String CODE_AND_TEST = """
			diff --git a/src/main/java/x/OrderService.java b/src/main/java/x/OrderService.java
			--- a/src/main/java/x/OrderService.java
			+++ b/src/main/java/x/OrderService.java
			@@ -1,2 +1,4 @@
			 class OrderService {
			+import java.util.List;
			+	Order findLatestByCustomer(String id) { return null; }
			 }
			diff --git a/src/test/java/x/OrderServiceTest.java b/src/test/java/x/OrderServiceTest.java
			--- a/src/test/java/x/OrderServiceTest.java
			+++ b/src/test/java/x/OrderServiceTest.java
			@@ -1,2 +1,3 @@
			 class OrderServiceTest {
			+	void returnsLatest() {}
			 }
			""";

	@Test
	void oneQueryPerProductionFileWithImportsDroppedAndCamelCaseSplit() {
		var queries = KnowledgeRetriever.buildQueries(DiffParser.parse(CODE_AND_TEST).files());

		assertThat(queries).singleElement().satisfies(q -> {
			assertThat(q).startsWith("Order Service.java\n");
			assertThat(q).contains("find Latest By Customer").doesNotContain("import");
		});
	}

	@Test
	void aTestOnlyChangeStillGetsQueries() {
		String testOnly = CODE_AND_TEST.substring(CODE_AND_TEST.indexOf("diff --git a/src/test"));

		assertThat(KnowledgeRetriever.buildQueries(DiffParser.parse(testOnly).files()))
				.singleElement().satisfies(q -> assertThat(q).contains("returns Latest"));
	}
}
