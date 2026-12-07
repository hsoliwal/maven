/*
 * SPDX-FileCopyrightText: 2026 Contributors to the Synexia Project
 * SPDX-License-Identifier: Apache-2.0
 */
package io.synexia.maven.analysis;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;

/** Hermetic Java 17 contract suite: runs without Maven, PMD or Checkstyle binaries. */
public final class AnalyzerXmlNormalizerContractTestMain {
    private AnalyzerXmlNormalizerContractTestMain() {}

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("m3-xml-adapter-");
        Files.createDirectories(root.resolve("src"));
        Files.createDirectories(root.resolve("target"));
        try {
            checkstyle(root);
            pmd(root);
            spotbugs(root);
            cpd(root);
            sarif(root);
            codeqlSarif(root);
            sarifArtifactIdentity(root);
            semgrep(root);
            refusal(root);
            cli(root);
            cliBoundedInput();
            System.out.println("M3_ANALYZER_XML_ADAPTER_CONTRACT_PASS");
        } finally {
            Files.walk(root)
                    .sorted(java.util.Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException failure) {
                            throw new IllegalStateException(failure);
                        }
                    });
        }
    }

    private static void checkstyle(Path root) throws Exception {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <checkstyle version="10.0">
                  <file name="src/B.java">
                    <error line="2" severity="warning" message="Unused import"
                           source="com.puppycrawl.tools.checkstyle.checks.imports.UnusedImportsCheck"/>
                  </file>
                  <file name="src/A.java">
                    <error line="1" column="2" severity="error"
                           source="EmptyBlock" message="Missing &amp; required block"/>
                  </file>
                </checkstyle>
                """;
        var a = convert(root, AnalyzerXmlNormalizer.Format.CHECKSTYLE,
                AnalyzerXmlNormalizer.Status.COMPLETE, xml);
        var b = convert(root, AnalyzerXmlNormalizer.Format.CHECKSTYLE,
                AnalyzerXmlNormalizer.Status.COMPLETE, xml.replace(
                        "<file name=\"src/B.java\">", "<file name=\"src/B.java\">"));
        check(a.count() == 2 && a.sha256().equals(b.sha256()), "stable Checkstyle bytes");
        String report = new String(a.bytes(), StandardCharsets.UTF_8);
        check(report.startsWith("M3-STATIC-ANALYSIS-V1\nstatus\tCOMPLETE\n"), "v1 header");
        check(report.indexOf("src/A.java") < report.indexOf("src/B.java"), "canonical numeric/path order");
        check(report.contains("EmptyBlock\tERROR\tsrc/A.java\t1\t2\t"), "Checkstyle ERROR");
        check(report.contains("com.puppycrawl.tools.checkstyle.checks.imports.UnusedImportsCheck"),
                "original Checkstyle rule name preserved");
        check(report.contains(Base64.getUrlEncoder().withoutPadding().encodeToString(
                "Missing & required block".getBytes(StandardCharsets.UTF_8))), "message encoding");
        check(a.bytes() != a.bytes(), "defensively copied result bytes");
    }

    private static void pmd(Path root) throws Exception {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <pmd xmlns="http://pmd.sourceforge.net/report/2.0.0" version="7.0.0">
                  <file name="src/Z.java">
                    <violation beginline="23" begincolumn="9" rule="UnusedImports"
                               ruleset="Best Practices" priority="3">
                        Unused import statement.
                    </violation>
                  </file>
                  <file name="src/A.java">
                    <violation beginline="3" begincolumn="1" rule="CloseResource"
                               ruleset="Error Prone" priority="2">Close resource.</violation>
                  </file>
                  <suppressedviolation filename="src/C.java" suppressiontype="@SuppressWarnings"/>
                </pmd>
                """;
        var r = convert(root, AnalyzerXmlNormalizer.Format.PMD,
                AnalyzerXmlNormalizer.Status.COMPLETE, xml);
        String report = new String(r.bytes(), StandardCharsets.UTF_8);
        check(r.count() == 2, "PMD omitted suppressed results");
        check(report.indexOf("src/A.java") < report.indexOf("src/Z.java"), "PMD path sorting");
        check(report.contains("Error Prone.CloseResource\tERROR\tsrc/A.java\t3\t1"), "PMD priority 2");
        check(report.contains("Best Practices.UnusedImports\tWARNING\tsrc/Z.java\t23\t9"), "PMD priority 3");

        String failed = """
                <pmd xmlns="http://pmd.sourceforge.net/report/2.0.0">
                  <error filename="src/A.java" msg="parser failed"/>
                  <configerror rule="BadConfig" msg="invalid rules"/>
                </pmd>
                """;
        refusal(root, AnalyzerXmlNormalizer.Format.PMD,
                AnalyzerXmlNormalizer.Status.COMPLETE, failed);
        var partial = convert(root, AnalyzerXmlNormalizer.Format.PMD,
                AnalyzerXmlNormalizer.Status.PARTIAL, failed);
        check(partial.count() == 2, "PMD configuration and processing errors retained");
        String out = new String(partial.bytes(), StandardCharsets.UTF_8);
        check(out.contains("status\tPARTIAL"), "original PMD status preserved");
        check(out.contains("PMD.ConfigError\tERROR\t\t0\t0"), "PMD project-wide config finding");
        check(out.contains("PMD.ProcessingError\tERROR\t\t0\t0"), "PMD project-wide parse finding");
    }

    private static void spotbugs(Path root) throws Exception {
        String original = """
                <?xml version="1.0" encoding="UTF-8"?>
                <BugCollection version="4.9.0">
                  <Project projectName="example">
                    <Jar>target/classes</Jar>
                    <SrcDir>src/main/java</SrcDir>
                  </Project>
                  <BugInstance type="NP_NULL_ON_SOME_PATH" priority="1" abbrev="NP" category="CORRECTNESS">
                    <ShortMessage>Possible null value</ShortMessage>
                    <LongMessage>Possible null dereference on the selected path</LongMessage>
                    <Class classname="example.A">
                      <SourceLine sourcepath="src/main/java/example/A.java" start="4" end="35"/>
                    </Class>
                    <Method classname="example.A" name="go" signature="()V" isStatic="false">
                      <SourceLine sourcepath="src/main/java/example/A.java" start="12"/>
                    </Method>
                    <SourceLine sourcepath="src/main/java/example/A.java" start="18" primary="true"/>
                  </BugInstance>
                  <BugInstance type="RV_RETURN_VALUE_IGNORED" priority="2" abbrev="RV" category="BAD_PRACTICE">
                    <UserAnnotation designation="MOSTLY_HARMLESS" user="reviewer" timestamp="1"/>
                    <Class classname="example.B">
                      <SourceLine sourcepath="src/main/java/example/B.java" start="22"/>
                    </Class>
                  </BugInstance>
                  <BugInstance type="DLS_DEAD_LOCAL_STORE" priority="3" abbrev="DLS" category="STYLE"/>
                  <Errors errors="0" missingClasses="0"/>
                </BugCollection>
                """;
        var report = convert(root, AnalyzerXmlNormalizer.Format.SPOTBUGS,
                AnalyzerXmlNormalizer.Status.COMPLETE, original);
        String text = new String(report.bytes(), StandardCharsets.UTF_8);
        check(report.count() == 3, "original SpotBugs bug count retained");
        check(text.contains("NP_NULL_ON_SOME_PATH\tERROR\tsrc/main/java/example/A.java\t18\t0\t"),
                "primary SpotBugs source line selected without guessing");
        check(text.contains("RV_RETURN_VALUE_IGNORED\tWARNING\tsrc/main/java/example/B.java\t22\t0\t"),
                "review-annotated original warnings remain present");
        check(text.contains("DLS_DEAD_LOCAL_STORE\tINFO\t\t0\t0\t"),
                "unlocated bug remains an explicit project-wide finding");
        check(text.contains(Base64.getUrlEncoder().withoutPadding().encodeToString(
                "Possible null dereference on the selected path".getBytes(StandardCharsets.UTF_8))),
                "original LongMessage preserved");
        check(text.indexOf("DLS_DEAD_LOCAL_STORE") < text.indexOf("NP_NULL_ON_SOME_PATH"),
                "canonical v1 path ordering retained");
        var repeated = convert(root, AnalyzerXmlNormalizer.Format.SPOTBUGS,
                AnalyzerXmlNormalizer.Status.COMPLETE, original);
        check(report.sha256().equals(repeated.sha256()), "SpotBugs report fingerprint is deterministic");

        String withErrors = """
                <BugCollection version="4.9.0">
                  <Errors errors="1" missingClasses="1"><MissingClass>example.ThirdParty</MissingClass></Errors>
                </BugCollection>
                """;
        refusal(root, AnalyzerXmlNormalizer.Format.SPOTBUGS,
                AnalyzerXmlNormalizer.Status.COMPLETE, withErrors);
        var partial = convert(root, AnalyzerXmlNormalizer.Format.SPOTBUGS,
                AnalyzerXmlNormalizer.Status.PARTIAL, withErrors);
        check(partial.count() == 1, "missing-class SpotBugs summary cannot disappear");
        check(new String(partial.bytes(), StandardCharsets.UTF_8)
                .contains("SpotBugs.AnalysisError\tERROR\t\t0\t0\t"), "project-wide analysis error retained");

        refusal(root, AnalyzerXmlNormalizer.Format.SPOTBUGS,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                "<BugCollection><BugInstance type=\"NP_NULL\" priority=\"5\"/></BugCollection>");
        refusal(root, AnalyzerXmlNormalizer.Format.SPOTBUGS,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                "<BugCollection><BugInstance type=\"NP_NULL\"/></BugCollection>");
        refusal(root, AnalyzerXmlNormalizer.Format.SPOTBUGS,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                "<BugCollection><BugInstance type=\"NP_NULL\" priority=\"1\">"
                        + "<SourceLine sourcepath=\"../outside/A.java\" start=\"2\"/>"
                        + "</BugInstance></BugCollection>");
        refusal(root, AnalyzerXmlNormalizer.Format.SPOTBUGS,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                "<!DOCTYPE BugCollection [<!ENTITY leak SYSTEM \"file:///etc/passwd\">]>"
                        + "<BugCollection><BugInstance type=\"NP_NULL\" priority=\"1\">"
                        + "<LongMessage>&leak;</LongMessage></BugInstance></BugCollection>");
        refusal(root, AnalyzerXmlNormalizer.Format.SPOTBUGS,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                "<BugCollection><UnknownV2/></BugCollection>");
        refusal(root, AnalyzerXmlNormalizer.Format.SPOTBUGS,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                "<BugCollection><BugInstance type=\"NP_NULL\" priority=\"1\"/>"
                        + "<BugInstance type=\"NP_NULL\" priority=\"1\"/></BugCollection>");
    }

    private static void cpd(Path root) throws Exception {
        String modern = """
                <?xml version="1.0" encoding="UTF-8"?>
                <pmd-cpd xmlns="https://pmd-code.org/schema/cpd-report"
                         version="1.0.0" pmdVersion="7.17.0">
                  <file path="src/A.java" totalNumberOfTokens="200"/>
                  <duplication lines="8" tokens="44">
                    <file path="src/B.java" line="18" column="3" endline="25"
                          endcolumn="4" begintoken="44" endtoken="87"/>
                    <file path="src/A.java" line="2" column="1" endline="9"
                          endcolumn="3" begintoken="12" endtoken="55"/>
                    <codefragment><![CDATA[duplicate
                      code fragment
                    ]]></codefragment>
                  </duplication>
                </pmd-cpd>
                """;
        var report = convert(root, AnalyzerXmlNormalizer.Format.CPD,
                AnalyzerXmlNormalizer.Status.COMPLETE, modern);
        String output = new String(report.bytes(), StandardCharsets.UTF_8);
        check(report.count() == 2, "original CPD group has both occurrences");
        check(output.contains("PMD.CPD.Duplication\tWARNING\tsrc/A.java\t2\t1\t"),
                "first CPD occurrence preserves original file, line and column");
        check(output.contains("PMD.CPD.Duplication\tWARNING\tsrc/B.java\t18\t3\t"),
                "second CPD occurrence preserves original file, line and column");
        check(output.indexOf("src/A.java") < output.indexOf("src/B.java"),
                "CPD findings have canonical path order");
        check(!output.contains("duplicate\n"), "source code fragments are never copied into findings");
        String originalMessage = output.lines()
                .filter(line -> line.startsWith("PMD.CPD.Duplication"))
                .findFirst().orElseThrow().split("\t", -1)[5];
        String decoded = new String(Base64.getUrlDecoder().decode(originalMessage), StandardCharsets.UTF_8);
        check(decoded.contains("8 lines, 44 tokens; occurrence 1/2"),
                "CPD group sizes and occurrence index retained");
        int first = modern.indexOf("<file path=\"src/B.java\"");
        int second = modern.indexOf("<file path=\"src/A.java\" line=\"2\"");
        int fragment = modern.indexOf("<codefragment", second);
        check(first >= 0 && second > first && fragment > second, "original XML group boundaries");
        String reordered = modern.substring(0, first) + modern.substring(second, fragment)
                + modern.substring(first, second) + modern.substring(fragment);
        check(!modern.equals(reordered), "the fixture must genuinely reverse CPD occurrence order");
        var reorderedReport = convert(root, AnalyzerXmlNormalizer.Format.CPD,
                AnalyzerXmlNormalizer.Status.COMPLETE, reordered);
        check(report.sha256().equals(reorderedReport.sha256()),
                "original CPD occurrence-order permutations retain the same digest");

        String legacy = """
                <pmd-cpd><duplication lines="5" tokens="23">
                  <file path="src/A.java" line="11"/>
                  <file path="src/B.java" line="15"/>
                  <codefragment><![CDATA[original fragment]]></codefragment>
                </duplication></pmd-cpd>
                """;
        check(convert(root, AnalyzerXmlNormalizer.Format.CPD,
                AnalyzerXmlNormalizer.Status.COMPLETE, legacy).count() == 2,
                "legacy unqualified CPD XML is supported without guessed columns");

        String sameFile = """
                <pmd-cpd><duplication lines="3" tokens="18">
                  <file path="src/A.java" line="30"/>
                  <file path="src/A.java" line="12"/>
                  <file path="src/A.java" line="44"/>
                  <codefragment><![CDATA[one original group]]></codefragment>
                </duplication></pmd-cpd>
                """;
        var sameFileResult = convert(root, AnalyzerXmlNormalizer.Format.CPD,
                AnalyzerXmlNormalizer.Status.COMPLETE, sameFile);
        check(sameFileResult.count() == 3,
                "CPD duplication locations within one file are not collapsed");
        String sameFileV1 = new String(sameFileResult.bytes(), StandardCharsets.UTF_8);
        check(sameFileV1.indexOf("src/A.java\t12\t0\t")
                < sameFileV1.indexOf("src/A.java\t30\t0\t"),
                "CPD same-file source lines retain canonical numeric ordering");
        check(sameFileV1.indexOf("src/A.java\t30\t0\t")
                < sameFileV1.indexOf("src/A.java\t44\t0\t"),
                "third original CPD location is retained");


        String error = """
                <pmd-cpd xmlns="https://pmd-code.org/schema/cpd-report">
                  <error filename="src/Bad.java" msg="tokenizer failed"/>
                </pmd-cpd>
                """;
        refusal(root, AnalyzerXmlNormalizer.Format.CPD, AnalyzerXmlNormalizer.Status.COMPLETE, error);
        var partial = convert(root, AnalyzerXmlNormalizer.Format.CPD,
                AnalyzerXmlNormalizer.Status.PARTIAL, error);
        check(partial.count() == 1, "recoverable original CPD processing failure retained");
        check(new String(partial.bytes(), StandardCharsets.UTF_8)
                .contains("PMD.CPD.AnalysisError\tERROR\t\t0\t0\t"),
                "incomplete CPD analysis is not a clean report");

        refusal(root, AnalyzerXmlNormalizer.Format.CPD,
                AnalyzerXmlNormalizer.Status.COMPLETE, modern.replace(
                        "src/A.java", "../outside/A.java"));
        refusal(root, AnalyzerXmlNormalizer.Format.CPD,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                "<pmd-cpd xmlns=\"https://untrusted.example/cpd\"/>");
        refusal(root, AnalyzerXmlNormalizer.Format.CPD,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                "<pmd-cpd><duplication lines=\"4\" tokens=\"23\">"
                        + "<file path=\"src/A.java\" line=\"1\"/>"
                        + "<codefragment>x</codefragment></duplication></pmd-cpd>");
        refusal(root, AnalyzerXmlNormalizer.Format.CPD,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                "<pmd-cpd><duplication lines=\"4\" tokens=\"23\">"
                        + "<file path=\"src/A.java\" line=\"1\"/>"
                        + "<file path=\"src/B.java\" line=\"2\"/></duplication></pmd-cpd>");
        refusal(root, AnalyzerXmlNormalizer.Format.CPD,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                "<pmd-cpd><duplication lines=\"0\" tokens=\"23\">"
                        + "<file path=\"src/A.java\" line=\"1\"/>"
                        + "<file path=\"src/B.java\" line=\"2\"/>"
                        + "<codefragment>x</codefragment></duplication></pmd-cpd>");
        refusal(root, AnalyzerXmlNormalizer.Format.CPD,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                "<pmd-cpd><duplication lines=\"4\" tokens=\"23\">"
                        + "<file path=\"src/A.java\" line=\"1\"/>"
                        + "<file path=\"src/A.java\" line=\"1\"/>"
                        + "<codefragment>x</codefragment></duplication></pmd-cpd>");
        refusal(root, AnalyzerXmlNormalizer.Format.CPD,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                "<!DOCTYPE pmd-cpd [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>"
                        + "<pmd-cpd><duplication lines=\"4\" tokens=\"23\">"
                        + "<file path=\"src/A.java\" line=\"1\"/>"
                        + "<file path=\"src/B.java\" line=\"2\"/>"
                        + "<codefragment>&x;</codefragment></duplication></pmd-cpd>");
    }

    private static void sarif(Path root) throws Exception {
        String json = """
                {
                  "version": "2.1.0",
                  "runs": [{
                    "results": [
                      {
                        "ruleId": "java/sql-injection",
                        "level": "error",
                        "message": { "text": "Untrusted\\nquery input" },
                        "locations": [{
                          "physicalLocation": {
                            "artifactLocation": { "uri": "src/A.java", "uriBaseId": "%%SRCROOT%%" },
                            "region": { "startLine": 22, "startColumn": 3 }
                          }
                        }]
                      },
                      {
                        "ruleId": "java/path-traversal",
                        "level": "warning",
                        "message": { "markdown": "Unsafe access" },
                        "locations": [{
                          "physicalLocation": {
                            "artifactLocation": { "index": 0 },
                            "region": { "startLine": 7 }
                          }
                        }]
                      },
                      { "ruleId": "java/information", "level": "note",
                        "message": { "text": "Project-wide observation" }, "locations": [] },
                      { "kind": "pass" }
                    ],
                    "artifacts": [{ "location": { "uri": "src/B.java", "uriBaseId": "%%SRCROOT%%" } }],
                    "originalUriBaseIds": { "%%SRCROOT%%": { "uri": "%s" } },
                    "invocations": [{ "executionSuccessful": true }],
                    "tool": { "driver": { "name": "CodeQL" } }
                  }]
                }
                """.formatted(root.toUri().toASCIIString());
        var report = convert(root, AnalyzerXmlNormalizer.Format.SARIF,
                AnalyzerXmlNormalizer.Status.COMPLETE, json);
        String output = new String(report.bytes(), StandardCharsets.UTF_8);
        check(report.count() == 3, "original SARIF findings and pass-kind exclusion");
        check(output.contains("CodeQL.java/sql-injection\tERROR\tsrc/A.java\t22\t3\t"),
                "CodeQL original rule and physical location retained");
        check(output.contains("CodeQL.java/path-traversal\tWARNING\tsrc/B.java\t7\t0\t"),
                "CodeQL original indexed artifact resolved after result field");
        check(output.contains("CodeQL.java/information\tINFO\t\t0\t0\t"),
                "SARIF without physical location retained as project-wide");
        check(output.contains(Base64.getUrlEncoder().withoutPadding()
                .encodeToString("Untrusted query input".getBytes(StandardCharsets.UTF_8))),
                "multiline original SARIF message normalized without inventing findings");
        check(report.sha256().equals(convert(root, AnalyzerXmlNormalizer.Format.SARIF,
                AnalyzerXmlNormalizer.Status.COMPLETE, json).sha256()),
                "SARIF normalization deterministic over original bytes");

        String nested = """
                {"version":"2.1.0","runs":[{
                  "tool":{"driver":{"name":"Semgrep"}},
                  "originalUriBaseIds":{
                    "%%PROJECT%%":{"uri":"%s"},
                    "%%SRCROOT%%":{"uri":"src/","uriBaseId":"%%PROJECT%%"}
                  },
                  "results":[{"ruleId":"rules.strict","level":"warning",
                    "message":{"text":"Avoid this call"},
                    "locations":[{"physicalLocation":{
                      "artifactLocation":{"uri":"Nested.java","uriBaseId":"%%SRCROOT%%"},
                      "region":{"startLine":1,"startColumn":1}
                    }}]
                  }]
                }]}
                """.formatted(root.toUri().toASCIIString());
        String mapped = new String(convert(root, AnalyzerXmlNormalizer.Format.SARIF,
                AnalyzerXmlNormalizer.Status.COMPLETE, nested).bytes(), StandardCharsets.UTF_8);
        check(mapped.contains("Semgrep.rules.strict\tWARNING\tsrc/Nested.java\t1\t1\t"),
                "nested original SARIF URI bases resolve without source reads");

        String remoteRoot = "//original.invalid" + root.toUri().getRawPath();
        refusal(root, AnalyzerXmlNormalizer.Format.SARIF, AnalyzerXmlNormalizer.Status.COMPLETE,
                json.replace("src/A.java", remoteRoot + "src/A.java"));
        refusal(root, AnalyzerXmlNormalizer.Format.SARIF, AnalyzerXmlNormalizer.Status.COMPLETE,
                json.replace("src/B.java", remoteRoot + "src/B.java"));
        refusal(root, AnalyzerXmlNormalizer.Format.SARIF, AnalyzerXmlNormalizer.Status.COMPLETE,
                json.replace(root.toUri().toASCIIString(), remoteRoot));
        refusal(root, AnalyzerXmlNormalizer.Format.SARIF, AnalyzerXmlNormalizer.Status.COMPLETE,
                json.replace("src/A.java", "file:" + remoteRoot + "src/A.java"));
        String localEncoded = new String(convert(root, AnalyzerXmlNormalizer.Format.SARIF,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                json.replace("src/A.java", "src/Space%20Name.java")).bytes(), StandardCharsets.UTF_8);
        check(localEncoded.contains("src/Space Name.java"), "local percent-encoded source URI retained");
        String localFile = new String(convert(root, AnalyzerXmlNormalizer.Format.SARIF,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                json.replace("src/A.java", root.resolve("src/Space Name.java").toUri().toASCIIString()))
                .bytes(), StandardCharsets.UTF_8);
        check(localFile.equals(localEncoded), "local file URI and relative source URI preserve identical facts");

        String failing = """
                {"version":"2.1.0","runs":[{"tool":{"driver":{"name":"CodeQL"}},
                   "results":[],"invocations":[{"executionSuccessful":false}]}]}
                """;
        refusal(root, AnalyzerXmlNormalizer.Format.SARIF, AnalyzerXmlNormalizer.Status.COMPLETE, failing);
        String partial = new String(convert(root, AnalyzerXmlNormalizer.Format.SARIF,
                AnalyzerXmlNormalizer.Status.PARTIAL, failing).bytes(), StandardCharsets.UTF_8);
        check(partial.contains("SARIF.ToolExecutionError\tERROR\t\t0\t0\t"),
                "failed source invocation is not interpreted as zero violations");

        refusal(root, AnalyzerXmlNormalizer.Format.SARIF,
                AnalyzerXmlNormalizer.Status.COMPLETE, json.replace("\"2.1.0\"", "\"3.0.0\""));
        refusal(root, AnalyzerXmlNormalizer.Format.SARIF, AnalyzerXmlNormalizer.Status.COMPLETE,
                json.replace("\"%SRCROOT%\": { \"uri\":", "\"OTHER\": { \"uri\":"));
        refusal(root, AnalyzerXmlNormalizer.Format.SARIF, AnalyzerXmlNormalizer.Status.COMPLETE,
                json.replace("src/A.java", "../outside/A.java"));
        refusal(root, AnalyzerXmlNormalizer.Format.SARIF, AnalyzerXmlNormalizer.Status.COMPLETE,
                json.replace("src/A.java", "https://untrusted.invalid/source.java"));
        refusal(root, AnalyzerXmlNormalizer.Format.SARIF, AnalyzerXmlNormalizer.Status.COMPLETE,
                json.replace("\"level\": \"error\"", "\"level\": \"fatal\""));
        refusal(root, AnalyzerXmlNormalizer.Format.SARIF, AnalyzerXmlNormalizer.Status.COMPLETE,
                json.replace("\"name\": \"CodeQL\"", "\"untrusted\": \"CodeQL\""));
        refusal(root, AnalyzerXmlNormalizer.Format.SARIF, AnalyzerXmlNormalizer.Status.COMPLETE,
                json.replace("\"ruleId\": \"java/sql-injection\",", ""));
        refusal(root, AnalyzerXmlNormalizer.Format.SARIF, AnalyzerXmlNormalizer.Status.COMPLETE,
                json.replace("\"version\": \"2.1.0\",", ""));
        refusal(root, AnalyzerXmlNormalizer.Format.SARIF, AnalyzerXmlNormalizer.Status.COMPLETE,
                "{ \"version\": \"2.1.0\", \"runs\": [}");
        refusal(root, AnalyzerXmlNormalizer.Format.SARIF, AnalyzerXmlNormalizer.Status.COMPLETE,
                "{\"version\":\"2.1.0\",\"version\":\"2.1.0\",\"runs\":[]}");
        String cyclicUriBase = """
                {"version":"2.1.0","runs":[{
                  "tool":{"driver":{"name":"CodeQL"}},
                  "originalUriBaseIds":{"A":{"uri":"src/","uriBaseId":"A"}},
                  "results":[{"ruleId":"rule","level":"warning",
                    "message":{"text":"original finding"},
                    "locations":[{"physicalLocation":{
                      "artifactLocation":{"uri":"Test.java","uriBaseId":"A"},
                      "region":{"startLine":1}
                    }}]
                  }]
                }]}
                """;
        refusal(root, AnalyzerXmlNormalizer.Format.SARIF,
                AnalyzerXmlNormalizer.Status.COMPLETE, cyclicUriBase);
        String unresolvedIndex = """
                {"version":"2.1.0","runs":[{
                  "tool":{"driver":{"name":"CodeQL"}},
                  "artifacts":[{"description":{"text":"no physical URI"}}],
                  "results":[{"ruleId":"rule","message":{"text":"source unknown"},
                    "locations":[{"physicalLocation":{
                      "artifactLocation":{"index":0}
                    }}]
                  }]
                }]}
                """;
        refusal(root, AnalyzerXmlNormalizer.Format.SARIF,
                AnalyzerXmlNormalizer.Status.COMPLETE, unresolvedIndex);

    }

    /** Selected original CodeQL 2.27.6 output shape; the separate runtime proof executes CodeQL itself. */
    private static void codeqlSarif(Path root) throws Exception {
        String descriptor = "{\"id\":\"java/synexia-parser-declaration\","
                + "\"defaultConfiguration\":{\"enabled\":true,\"level\":\"note\"}}";
        String ruleReference = "\"rule\":{\"id\":\"java/synexia-parser-declaration\",\"index\":0},";
        String location = "\"uri\":\"io/synexia/gradle/quality/M3AnalysisV1.java\","
                + "\"uriBaseId\":\"%SRCROOT%\",\"index\":0";
        String result = "{\"ruleId\":\"java/synexia-parser-declaration\",\"ruleIndex\":0,"
                + ruleReference + "\"message\":{\"text\":\"Public M3 analysis parser is present.\"},"
                + "\"locations\":[{\"physicalLocation\":{\"artifactLocation\":{" + location + "},"
                + "\"region\":{\"startLine\":189,\"startColumn\":28,\"endColumn\":33}}}]}";
        String metadata = "\"tool\":{\"driver\":{\"name\":\"CodeQL\",\"rules\":[" + descriptor + "]}},"
                + "\"invocations\":[{\"executionSuccessful\":true}],"
                + "\"artifacts\":[{\"location\":{" + location + "}}]";
        String json = "{\"version\":\"2.1.0\",\"runs\":[{\"results\":[" + result + "]," + metadata + "}]}";
        String expected = "CodeQL.java/synexia-parser-declaration\tINFO\t"
                + "io/synexia/gradle/quality/M3AnalysisV1.java\t189\t28\t";
        String output = sarifText(root, json);
        check(output.contains(expected), "original CodeQL driver note and caller-bound source root retained");
        check(output.equals(sarifText(root,
                "{\"version\":\"2.1.0\",\"runs\":[{" + metadata + ",\"results\":[" + result + "]}]}")),
                "original rule defaults do not depend on JSON field order");
        String indexed = json.replace("\"artifactLocation\":{" + location + "}",
                "\"artifactLocation\":{\"index\":0}");
        check(!indexed.equals(json) && output.equals(sarifText(root, indexed)),
                "implicit source root has identical direct and indexed artifact semantics");
        check(sarifText(root, json.replace("\"level\":\"note\"", "\"level\":\"error\""))
                .contains(expected.replace("\tINFO\t", "\tERROR\t")),
                "original driver error default retained");
        String explicit = json.replace("\"message\":", "\"level\":\"warning\",\"message\":");
        check(sarifText(root, explicit).contains(expected.replace("\tINFO\t", "\tWARNING\t")),
                "explicit original result level overrides its driver rule default");
        check(sarifText(root, json.replace(",\"defaultConfiguration\":{\"enabled\":true,\"level\":\"note\"}", ""))
                .contains(expected.replace("\tINFO\t", "\tWARNING\t")),
                "missing driver default preserves original fail-result warning fallback");
        String noIndex = json.replace("\"ruleIndex\":0,", "").replace(ruleReference, "");
        check(output.equals(sarifText(root, noIndex)), "exact rule identifier resolves its unique driver default");
        check(sarifText(root, noIndex.replace(",\"rules\":[" + descriptor + "]", ""))
                .contains(expected.replace("\tINFO\t", "\tWARNING\t")),
                "reports without rule metadata keep the original warning fallback");
        check(output.equals(sarifText(root, json.replace("\"ruleIndex\":0,", "\"ruleIndex\":-1,"))),
                "explicit absent legacy index does not override the supported rule reference");

        String mapped = json.replace("\"results\":", "\"originalUriBaseIds\":{\"%SRCROOT%\":{\"uri\":\""
                + root.resolve("mapped").toUri().toASCIIString() + "/\"}},\"results\":");
        check(sarifText(root, mapped).contains(expected.replace("\tio/", "\tmapped/io/")),
                "explicit source maps retain their original mapping instead of the fallback");
        String override = "\"ruleConfigurationOverrides\":[{\"descriptor\":{\"index\":0},"
                + "\"configuration\":{\"level\":\"error\"}}],";
        String withOverride = json.replace("\"executionSuccessful\":", override + "\"executionSuccessful\":");
        String component = "\"toolComponent\":{\"index\":0},";
        String withComponent = json.replace(ruleReference, ruleReference.replace("{\"id\":", "{" + component + "\"id\":"));
        check(sarifText(root, explicit.replace("\"executionSuccessful\":", override + "\"executionSuccessful\":"))
                .contains(expected.replace("\tINFO\t", "\tWARNING\t")),
                "explicit severity does not require invocation override inference");
        check(sarifText(root, withComponent.replace("\"message\":", "\"level\":\"warning\",\"message\":"))
                .contains(expected.replace("\tINFO\t", "\tWARNING\t")),
                "explicit severity does not require extension descriptor inference");
        check(output.equals(sarifText(root, json.replace("\"executionSuccessful\":",
                "\"ruleConfigurationOverrides\":[],\"executionSuccessful\":"))),
                "empty override arrays introduce no configuration inference");
        for (String kind : new String[] {"open", "informational", "review"}) {
            String observation = json.replace("\"message\":", "\"kind\":\"" + kind + "\",\"message\":");
            check(sarifText(root, observation.replace("\"level\":\"note\"", "\"level\":\"error\""))
                    .contains(expected), "non-fail omitted level is none, independent of rule default: " + kind);
            refusal(root, AnalyzerXmlNormalizer.Format.SARIF, AnalyzerXmlNormalizer.Status.COMPLETE,
                    observation.replace("\"message\":", "\"level\":\"warning\",\"message\":"));
        }
        String hierarchical = noIndex.replace("\"ruleId\":\"java/synexia-parser-declaration\"",
                "\"ruleId\":\"java/synexia-parser-declaration/sub\"");
        try {
            sarifText(root, hierarchical);
            throw new AssertionError("unsupported hierarchical default inferred as warning");
        } catch (IOException expectedHierarchy) {
            check(expectedHierarchy.getMessage().contains("unsupported hierarchical SARIF rule association"),
                    "id-only hierarchy must reach the documented inference refusal");
        }
        String outOfRange = json.replace("\"ruleIndex\":0", "\"ruleIndex\":1")
                .replace(ruleReference, ruleReference.replace("\"index\":0", "\"index\":1"));
        try {
            sarifText(root, outOfRange);
            throw new AssertionError("out-of-range descriptor index accepted");
        } catch (IOException expectedIndex) {
            check(expectedIndex.getMessage().contains("rule index is outside the original driver"),
                    "equal invalid indexes must reach the descriptor bounds guard");
        }
        String[] invalid = {
            json.replace("%SRCROOT%", "%OTHER%"),
            json.replace("%SRCROOT%", "%srcroot%"),
            json.replace("\"results\":", "\"originalUriBaseIds\":{},\"results\":"),
            json.replace("\"results\":", "\"originalUriBaseIds\":{\"OTHER\":{\"uri\":\"src/\"}},\"results\":"),
            json.replace("\"results\":", "\"originalUriBaseIds\":{\"%SRCROOT%\":{\"uri\":\"src/\","
                    + "\"uriBaseId\":\"MISSING\"}},\"results\":"),
            json.replace("io/synexia/gradle/quality/M3AnalysisV1.java", "../outside.java"),
            json.replace("io/synexia/gradle/quality/M3AnalysisV1.java", "//original.invalid/source.java"),
            json.replace("io/synexia/gradle/quality/M3AnalysisV1.java", "https://original.invalid/source.java"),
            json.replace("\"rules\":[" + descriptor + "]", "\"rules\":[" + descriptor + "," + descriptor + "]"),
            json.replace("\"level\":\"note\"", "\"level\":\"fatal\""),
            json.replace("\"defaultConfiguration\":{\"enabled\":true,\"level\":\"note\"}", "\"defaultConfiguration\":[]"),
            json.replace("\"ruleIndex\":0", "\"ruleIndex\":1"),
            json.replace("\"ruleIndex\":0", "\"ruleIndex\":-2"),
            json.replace(ruleReference, ruleReference.replace("\"index\":0", "\"index\":1")),
            json.replace(ruleReference, ruleReference.replace("java/synexia-parser-declaration", "other.rule")),
            json.replace(descriptor, descriptor.replace("java/synexia-parser-declaration", "other.rule")),
            json.replace("\"ruleId\":\"java/synexia-parser-declaration\",", ""),
            json.replace(result, result.replace("java/synexia-parser-declaration", "java/synexia-parser-declaration/sub")),
            withOverride,
            withComponent,
            json.replace(ruleReference, ruleReference.replace("{\"id\":",
                    "{\"guid\":\"11111111-1111-1111-8888-111111111111\",\"id\":"))
        };
        for (String refused : invalid) {
            check(!refused.equals(json), "each CodeQL refusal fixture must alter the original shape");
            refusal(root, AnalyzerXmlNormalizer.Format.SARIF, AnalyzerXmlNormalizer.Status.COMPLETE, refused);
        }
        StringBuilder oversized = new StringBuilder("{\"version\":\"2.1.0\",\"runs\":[{\"tool\":{\"driver\":{"
                + "\"name\":\"CodeQL\",\"rules\":[");
        for (int i = 0; i <= 65_536; i++) {
            if (i != 0) {
                oversized.append(',');
            }
            oversized.append("{\"id\":\"rule.").append(i).append("\"}");
        }
        oversized.append("]}},\"results\":[]}]}");
        String atLimit = oversized.toString().replace(",{\"id\":\"rule.65536\"}", "");
        check(convert(root, AnalyzerXmlNormalizer.Format.SARIF, AnalyzerXmlNormalizer.Status.COMPLETE,
                atLimit).count() == 0, "exact descriptor budget is admitted");
        try {
            sarifText(root, oversized.toString());
            throw new AssertionError("oversized descriptor set accepted");
        } catch (IOException expectedBudget) {
            check(expectedBudget.getMessage().contains("rule descriptor budget exceeded"),
                    "descriptor overflow must fail at its own budget guard");
        }
        System.out.println("M3_ANALYZER_CODEQL_SARIF_CONTRACT_PASS");
    }

    /** Preserve equivalent redundant references; refuse contradictory original artifact identities. */
    private static void sarifArtifactIdentity(Path root) throws IOException {
        String direct = "{\"uri\":\"src/A.java\",\"index\":0}";
        String indexed = "[{\"location\":{\"uri\":\"src/A.java\",\"index\":0}}]";
        String good = artifactIdentity(direct, indexed, "");
        String result = sarifText(root, good);
        check(result.contains("CodeQL.identity\tINFO\tsrc/A.java\t1\t1\t"), "redundant artifact identity");
        check(result.equals(sarifText(root, artifactIdentity("{\"index\":0}", indexed, ""))),
                "indexed-only artifact identity remains valid");
        check(result.equals(sarifText(root, artifactIdentity("{\"uri\":\"src/A.java\"}", "[]", ""))),
                "URI-only artifact identity remains valid");
        String equivalent = artifactIdentity("{\"uri\":\"src/Space%20Name.java\",\"index\":0}",
                "[{\"location\":{\"uri\":\"Space%20Name.java\",\"uriBaseId\":\"SOURCE\",\"index\":0}}]",
                ",\"originalUriBaseIds\":{\"SOURCE\":{\"uri\":\"src/\"}}");
        check(sarifText(root, equivalent).contains("\tsrc/Space Name.java\t1\t1\t"),
                "compare resolved source identities rather than raw URI strings");
        String[] invalid = {
            artifactIdentity(direct, indexed.replace("src/A.java", "src/B.java"), ""),
            artifactIdentity(direct.replace("\"index\":0", "\"index\":1"), indexed, ""),
            artifactIdentity(direct, "[]", ""),
            artifactIdentity(direct, "[{\"description\":{\"text\":\"unlocated\"}}]", ""),
            artifactIdentity(direct, indexed.replace("src/A.java", "https://example.invalid/A.java"), ""),
            artifactIdentity(direct, indexed.replace("src/A.java", "../outside.java"), ""),
            artifactIdentity(direct, indexed.replace("\"index\":0", "\"uriBaseId\":\"UNKNOWN\",\"index\":0"), ""),
            artifactIdentity(direct, indexed.replace("\"index\":0", "\"index\":1"), "")
        };
        for (String input : invalid) {
            refusal(root, AnalyzerXmlNormalizer.Format.SARIF, AnalyzerXmlNormalizer.Status.PARTIAL, input);
        }
        System.out.println("M3_ANALYZER_SARIF_ARTIFACT_IDENTITY_CONTRACT_PASS");
    }

    private static String artifactIdentity(String location, String artifacts, String extra) {
        return "{\"version\":\"2.1.0\",\"runs\":[{\"tool\":{\"driver\":{\"name\":\"CodeQL\"}},"
                + "\"artifacts\":" + artifacts + extra + ",\"results\":[{\"ruleId\":\"identity\","
                + "\"level\":\"note\",\"message\":{\"text\":\"Original identity\"},\"locations\":[{"
                + "\"physicalLocation\":{\"artifactLocation\":" + location
                + ",\"region\":{\"startLine\":1,\"startColumn\":1}}}]}]}]}";
    }

    private static String sarifText(Path root, String json) throws IOException {
        return new String(convert(root, AnalyzerXmlNormalizer.Format.SARIF,
                AnalyzerXmlNormalizer.Status.COMPLETE, json).bytes(), StandardCharsets.UTF_8);
    }

    private static void semgrep(Path root) throws Exception {
        String original = """
                {
                  "version": "1.166.0",
                  "results": [
                    {
                      "check_id": "java.security.sql-injection",
                      "path": "src/B.java",
                      "start": {"line": 22, "col": 4, "offset": 123},
                      "end": {"line": 22, "col": 9},
                      "extra": {
                        "severity": "CRITICAL",
                        "message": "Untrusted\\nSQL query",
                        "fingerprint": "abc/1",
                        "metadata": {"cwe": ["CWE-89"]},
                        "lines": "source code that must never enter an M3 report",
                        "fix": "secret fix that must not be copied",
                        "is_ignored": false
                      }
                    },
                    {
                      "check_id": "java.style.rule",
                      "path": "src/A.java",
                      "start": {"line": 3, "col": 1},
                      "end": {"line": 4, "col": 1},
                      "extra": {
                        "severity": "MEDIUM",
                        "message": "Original warning",
                        "metadata": {},
                        "fingerprint": "def/1",
                        "lines": "sensitive source line"
                      }
                    },
                    {
                      "check_id": "java.nosem.ignored",
                      "path": "src/Ignored.java",
                      "start": {"line": 1, "col": 1},
                      "end": {"line": 1, "col": 2},
                      "extra": {
                        "severity": "HIGH",
                        "message": "Original suppressed match",
                        "metadata": {},
                        "fingerprint": "xyz/1",
                        "lines": "suppressed source",
                        "is_ignored": true
                      }
                    }
                  ],
                  "errors": [],
                  "paths": { "scanned": ["src/A.java", "src/B.java"], "skipped": [] }
                }
                """;
        var report = convert(root, AnalyzerXmlNormalizer.Format.SEMGREP,
                AnalyzerXmlNormalizer.Status.COMPLETE, original);
        String v1 = new String(report.bytes(), StandardCharsets.UTF_8);
        check(report.count() == 2, "Semgrep findings are distinct from original ignored matches");
        check(v1.indexOf("src/A.java") < v1.indexOf("src/B.java"),
                "Semgrep normalized facts retain numeric/path canonical ordering");
        check(v1.contains("java.style.rule\tWARNING\tsrc/A.java\t3\t1\t"),
                "Semgrep MEDIUM mapped to explicit display WARNING");
        check(v1.contains("java.security.sql-injection\tERROR\tsrc/B.java\t22\t4\t"),
                "Semgrep CRITICAL maps to explicit display ERROR");
        check(v1.contains(Base64.getUrlEncoder().withoutPadding()
                .encodeToString("Untrusted SQL query".getBytes(StandardCharsets.UTF_8))),
                "multiline original Semgrep message normalized");
        check(!v1.contains("secret fix") && !v1.contains("sensitive source")
                && !v1.contains("ignored"), "Semgrep source/fixes/ignored matches not reintroduced");
        check(report.sha256().equals(convert(root, AnalyzerXmlNormalizer.Format.SEMGREP,
                AnalyzerXmlNormalizer.Status.COMPLETE, original).sha256()),
                "Semgrep native report digest is deterministic");

        String[] semgrepLevels = {
            "CRITICAL", "HIGH", "ERROR",
            "MEDIUM", "WARNING",
            "LOW", "INFO", "INVENTORY", "EXPERIMENT"
        };
        String[] nativeLevels = {
            "ERROR", "ERROR", "ERROR",
            "WARNING", "WARNING",
            "INFO", "INFO", "INFO", "INFO"
        };
        for (int i = 0; i < semgrepLevels.length; i++) {
            String typed = """
                    {"results":[{"check_id":"demo.rule","path":"src/A.java",
                      "start":{"line":1,"col":1},"end":{"line":1,"col":2},
                      "extra":{"message":"original severity","severity":"%s",
                        "metadata":{},"lines":"source not retained","fingerprint":"abc"}
                    }],"errors":[],"paths":{"scanned":["src/A.java"],"skipped":[]}}
                    """.formatted(semgrepLevels[i]);
            String evidence = new String(convert(root, AnalyzerXmlNormalizer.Format.SEMGREP,
                    AnalyzerXmlNormalizer.Status.COMPLETE, typed).bytes(), StandardCharsets.UTF_8);
            check(evidence.contains("demo.rule\t" + nativeLevels[i] + "\tsrc/A.java\t1\t1\t"),
                    "original Semgrep severity projection: " + semgrepLevels[i]);
        }

        String failed = """
                {"version":"1.166.0","results":[],"errors":[
                    {"code":2,"level":"error","type":"ParseError","message":"bad source"}
                 ],"paths":{"scanned":[],"skipped":[]}}
                """;
        refusal(root, AnalyzerXmlNormalizer.Format.SEMGREP,
                AnalyzerXmlNormalizer.Status.COMPLETE, failed);
        var partial = convert(root, AnalyzerXmlNormalizer.Format.SEMGREP,
                AnalyzerXmlNormalizer.Status.PARTIAL, failed);
        check(partial.count() == 1
                && new String(partial.bytes(), StandardCharsets.UTF_8)
                .contains("Semgrep.ScanError\tERROR\t\t0\t0\t"),
                "Semgrep source errors forbid complete and retain partial scan evidence");

        String empty = """
                {"results":[],"errors":[],"paths":{"scanned":[],"skipped":[]}}
                """;
        check(convert(root, AnalyzerXmlNormalizer.Format.SEMGREP,
                AnalyzerXmlNormalizer.Status.COMPLETE, empty).count() == 0,
                "original Semgrep empty findings are not invented");

        refusal(root, AnalyzerXmlNormalizer.Format.SEMGREP,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                original.replace("src/A.java", "../escape.java"));
        refusal(root, AnalyzerXmlNormalizer.Format.SEMGREP,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                original.replace("\"severity\": \"MEDIUM\"", "\"severity\": \"UNKNOWN\""));
        refusal(root, AnalyzerXmlNormalizer.Format.SEMGREP,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                original.replace("\"line\": 3", "\"line\": -2"));
        refusal(root, AnalyzerXmlNormalizer.Format.SEMGREP,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                original.replace("\"col\": 1", "\"col\": 0"));
        refusal(root, AnalyzerXmlNormalizer.Format.SEMGREP,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                original.replace("\"check_id\": \"java.style.rule\",", ""));
        refusal(root, AnalyzerXmlNormalizer.Format.SEMGREP,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                original.replace("\"errors\": [],", ""));
        refusal(root, AnalyzerXmlNormalizer.Format.SEMGREP,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                original.replace("\"paths\": {", "\"notPaths\": {"));
        refusal(root, AnalyzerXmlNormalizer.Format.SEMGREP,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                original.replace("\"results\": [", "\"results\": [], \"results\": ["));
        refusal(root, AnalyzerXmlNormalizer.Format.SEMGREP,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                original.replace("\"is_ignored\": false", "\"is_ignored\": \"false\""));
        refusal(root, AnalyzerXmlNormalizer.Format.SEMGREP,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                "{ \"results\": [ { \"check_id\": ");
    }

    private static void refusal(Path root) throws Exception {
        refusal(root, AnalyzerXmlNormalizer.Format.CHECKSTYLE,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                "<!DOCTYPE checkstyle [<!ENTITY secret SYSTEM \"file:///etc/passwd\">]>"
                        + "<checkstyle><file name=\"src/A.java\">"
                        + "<error line=\"1\" severity=\"error\" source=\"Rule\" message=\"&secret;\"/>"
                        + "</file></checkstyle>");
        refusal(root, AnalyzerXmlNormalizer.Format.CHECKSTYLE,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                "<checkstyle><file name=\"../outside.java\">"
                        + "<error line=\"1\" severity=\"error\" source=\"Rule\" message=\"x\"/>"
                        + "</file></checkstyle>");
        refusal(root, AnalyzerXmlNormalizer.Format.CHECKSTYLE,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                "<checkstyle><file name=\"src/A.java\">"
                        + "<error line=\"1\" severity=\"unknown\" source=\"Rule\" message=\"x\"/>"
                        + "</file></checkstyle>");
        refusal(root, AnalyzerXmlNormalizer.Format.PMD,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                "<pmd><file name=\"src/A.java\"><violation beginline=\"1\" priority=\"9\""
                        + " rule=\"R\">x</violation></file></pmd>");
        refusal(root, AnalyzerXmlNormalizer.Format.CHECKSTYLE,
                AnalyzerXmlNormalizer.Status.COMPLETE,
                "<checkstyle><file name=\"src/A.java\">"
                        + "<error line=\"1\" severity=\"error\" source=\"Rule\" message=\"x\"/>"
                        + "<error line=\"1\" severity=\"error\" source=\"Rule\" message=\"x\"/>"
                        + "</file></checkstyle>");
        refusal(root, AnalyzerXmlNormalizer.Format.CHECKSTYLE,
                AnalyzerXmlNormalizer.Status.COMPLETE, "<checkstyle><unknown/></checkstyle>");
        byte[] invalidUtf8 = {(byte) 0xc3, (byte) 0x28};
        try {
            AnalyzerXmlNormalizer.normalize(
                    AnalyzerXmlNormalizer.Format.CHECKSTYLE,
                    AnalyzerXmlNormalizer.Status.COMPLETE, root, invalidUtf8);
            throw new AssertionError("malformed UTF-8 accepted");
        } catch (IOException expected) {
            // Invalid XML must not generate a report.
        }
        byte[] tooLarge = new byte[AnalyzerXmlNormalizer.MAX_BYTES + 1];
        Arrays.fill(tooLarge, (byte) ' ');
        try {
            AnalyzerXmlNormalizer.normalize(
                    AnalyzerXmlNormalizer.Format.PMD,
                    AnalyzerXmlNormalizer.Status.COMPLETE, root, tooLarge);
            throw new AssertionError("input budget bypassed");
        } catch (IOException expected) {
            // Before parse.
        }
    }

    private static void cliBoundedInput() throws IOException {
        int max = AnalyzerXmlNormalizer.MAX_BYTES;
        check(NormalizeCli.readBoundedOriginal(InputStream.nullInputStream()).length == 0,
                "empty stream remains empty");
        byte[] small = {0, 1, -1};
        check(Arrays.equals(small, NormalizeCli.readBoundedOriginal(new java.io.ByteArrayInputStream(small))),
                "bounded read preserves exact bytes");
        GeneratedInput exact = new GeneratedInput(max);
        byte[] bytes = NormalizeCli.readBoundedOriginal(exact);
        check(bytes.length == max && bytes[0] == 42 && bytes[max - 1] == 42,
                "exact limit remains accepted");
        check(exact.consumed == max, "exact input consumption");
        GeneratedInput excessive = new GeneratedInput(4L * max);
        try {
            NormalizeCli.readBoundedOriginal(excessive);
            throw new AssertionError("growing report accepted above byte budget");
        } catch (IOException expected) {
            check("original analyzer report exceeds byte budget".equals(expected.getMessage()),
                    "specific byte budget refusal");
            check(excessive.consumed == (long) max + 1, "at most one excess byte consumed");
        }
    }

    private static final class GeneratedInput extends InputStream {
        private final long length;
        private long consumed;

        GeneratedInput(long length) {
            this.length = length;
        }

        @Override
        public int read() {
            if (consumed == length) {
                return -1;
            }
            consumed++;
            return 42;
        }

        @Override
        public int read(byte[] target, int offset, int count) {
            java.util.Objects.checkFromIndexSize(offset, count, target.length);
            if (count == 0) {
                return 0;
            }
            if (consumed == length) {
                return -1;
            }
            int n = (int) Math.min(count, length - consumed);
            Arrays.fill(target, offset, offset + n, (byte) 42);
            consumed += n;
            return n;
        }
    }

    /** Original CLI filesystem contract. */
    private static void cli(Path root) throws Exception {
        Path input = root.resolve("target/original.xml");
        Path report = root.resolve("target/result.tsv");
        Path digest = root.resolve("target/result.sha256");
        Files.writeString(input, "<checkstyle><file name=\"src/A.java\">"
                + "<error line=\"1\" severity=\"info\" source=\"Rule\" message=\"Message\"/>"
                + "</file></checkstyle>");
        NormalizeCli.main(new String[] {
                "CHECKSTYLE", "COMPLETE", root.toString(),
                input.toString(), report.toString(), digest.toString()
        });
        String result = Files.readString(report);
        String hash = Files.readString(digest).trim();
        check(result.contains("Rule\tINFO\tsrc/A.java\t1\t0\t"), "CLI status and location");
        check(AnalyzerXmlNormalizer.normalize(
                AnalyzerXmlNormalizer.Format.CHECKSTYLE, AnalyzerXmlNormalizer.Status.COMPLETE,
                root, Files.readAllBytes(input)).sha256().equals(hash), "output digest sidecar");

        try {
            NormalizeCli.main(new String[] {
                    "CHECKSTYLE", "COMPLETE", root.toString(),
                    input.toString(), root.resolve("../outside.tsv").toString(), digest.toString()
            });
            throw new AssertionError("outside root output accepted");
        } catch (IOException expected) {
            // No writes outside the project root.
        }
        cliLinkedInputAncestors(root, input, report, digest);
        cliInputAncestor(root);
    }

    private static void cliLinkedInputAncestors(Path root, Path input, Path report, Path digest) throws Exception {
        Path outside = Files.createTempDirectory("m3-xml-adapter-outside-");
        Path nested = outside.resolve("nested");
        Path external = nested.resolve("original.xml");
        Path outsideLink = root.resolve("outside-report-parent");
        Path insideLink = root.resolve("inside-report-parent");
        try {
            Files.createDirectory(nested);
            Files.copy(input, external);
            try {
                Files.createSymbolicLink(outsideLink, outside);
                Files.createSymbolicLink(insideLink, input.getParent());
            } catch (UnsupportedOperationException unavailable) {
                System.out.println("SKIP linked input ancestor contract: symbolic links unsupported");
                return;
            } catch (java.nio.file.FileSystemException unavailable) {
                if (System.getProperty("os.name").startsWith("Windows")) {
                    System.out.println("SKIP linked input ancestor contract: Windows link creation unavailable");
                    return;
                }
                throw unavailable;
            }
            byte[] originalReport = Files.readAllBytes(report);
            byte[] originalDigest = Files.readAllBytes(digest);
            byte[] originalExternal = Files.readAllBytes(external);
            refuseLinkedInput(root, outsideLink.resolve("nested/original.xml"), report, digest);
            refuseLinkedInput(root, insideLink.resolve(input.getFileName()), report, digest);
            check(Arrays.equals(originalReport, Files.readAllBytes(report)), "prior report must remain unchanged");
            check(Arrays.equals(originalDigest, Files.readAllBytes(digest)), "prior digest must remain unchanged");
            check(Arrays.equals(originalExternal, Files.readAllBytes(external)), "external report must remain unchanged");
        } finally {
            Files.deleteIfExists(outsideLink);
            Files.deleteIfExists(insideLink);
            Files.deleteIfExists(external);
            Files.deleteIfExists(nested);
            Files.deleteIfExists(outside);
        }
    }

    private static void refuseLinkedInput(Path root, Path input, Path report, Path digest) throws Exception {
        try {
            NormalizeCli.main(new String[] {
                    "CHECKSTYLE", "COMPLETE", root.toString(),
                    input.toString(), report.toString(), digest.toString()
            });
            throw new AssertionError("linked input ancestor accepted");
        } catch (IOException expected) {
            check("symlinked input ancestor refused".equals(expected.getMessage()), "specific input ancestor refusal");
        }
    }

    /** The link points only to another fixture directory in the same temporary project. */
    private static void cliInputAncestor(Path root) throws Exception {
        Path link = root.resolve("linked-reports");
        try {
            Files.createSymbolicLink(link, root.resolve("target"));
        } catch (UnsupportedOperationException | IOException unavailable) {
            System.out.println("M3_ANALYZER_SYMLINK_CONTRACT_SKIP: " + unavailable.getClass().getSimpleName());
            return;
        }
        Path report = root.resolve("target/linked-input.tsv");
        Path digest = root.resolve("target/linked-input.sha256");
        try {
            try {
                NormalizeCli.main(new String[] {
                        "CHECKSTYLE", "COMPLETE", root.toString(),
                        link.resolve("original.xml").toString(), report.toString(), digest.toString()
                });
                throw new AssertionError("symlinked input ancestor accepted");
            } catch (IOException expected) {
                check(expected.getMessage().contains("symlinked input ancestor"),
                        "input ancestor refusal must precede report publication");
            }
            check(!Files.exists(report) && !Files.exists(digest), "refused input must publish no output");
            System.out.println("M3_ANALYZER_SYMLINK_CONTRACT_PASS");
        } finally {
            Files.deleteIfExists(link);
        }
    }

    private static AnalyzerXmlNormalizer.Result convert(
            Path root, AnalyzerXmlNormalizer.Format format, AnalyzerXmlNormalizer.Status status, String xml)
            throws IOException {
        return AnalyzerXmlNormalizer.normalize(format, status, root, xml.getBytes(StandardCharsets.UTF_8));
    }

    private static void refusal(
            Path root, AnalyzerXmlNormalizer.Format format, AnalyzerXmlNormalizer.Status status, String xml)
            throws IOException {
        try {
            convert(root, format, status, xml);
            throw new AssertionError("unsafe report accepted: " + xml.substring(0, Math.min(70, xml.length())));
        } catch (IOException expected) {
            // Deliberate refusal.
        }
    }

    private static void check(boolean condition, String reason) {
        if (!condition) {
            throw new AssertionError(reason);
        }
    }
}
