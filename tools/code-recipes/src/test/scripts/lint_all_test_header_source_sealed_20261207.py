#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
# Exact source-bound mechanical witness, not actual OpenRewrite execution.
import hashlib
import pathlib
import sys

PRE = 'ebd80340998d82e8eeb6732f1f512013787ca95b5859648633790f3b77c3faf5'
POST = 'aab556e5d003d7b597c69585c0199793bf780dba2fb28bf345f180ca280dbe11'
ATOMS = [('import java.io.BufferedReader;\nimport java.io.IOException;', 'import java.io.BufferedReader;\nimport java.io.ByteArrayInputStream;\nimport java.io.IOException;'), ('import java.util.regex.Pattern;\n\nimport org.apache.maven.execution.BuildFailure;', 'import java.util.regex.Pattern;\n\nimport javax.xml.stream.XMLInputFactory;\nimport javax.xml.stream.XMLStreamConstants;\nimport javax.xml.stream.XMLStreamException;\nimport javax.xml.stream.XMLStreamReader;\n\nimport org.apache.maven.execution.BuildFailure;'), ('    private static final Pattern TESTSUITE = Pattern.compile("<testsuite\\\\b[^>]*>", Pattern.DOTALL);\n    private static final Pattern ATTRIBUTE = Pattern.compile("\\\\b(tests|failures|errors|skipped)=\\"(\\\\d+)\\"");\n', '    private static final List<String> TEST_COUNTERS = List.of("tests", "failures", "errors", "skipped");\n'), ('        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, "TEST-*.xml")) {\n            for (Path file : stream) {', '        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, "TEST-*.xml")) {\n            XMLInputFactory factory = XMLInputFactory.newDefaultFactory();\n            factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);\n            factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);\n            for (Path file : stream) {'), ('                Matcher suite = TESTSUITE.matcher(head(file, 8192));\n                if (suite.find()) {\n                    Matcher a = ATTRIBUTE.matcher(suite.group());\n                    while (a.find()) {\n                        int i = List.of("tests", "failures", "errors", "skipped")\n                                .indexOf(a.group(1));\n                        totals[i] += Long.parseLong(a.group(2));\n                    }\n                }', '                addTestSuiteCounts(factory, file, totals);'), ('        return totals[1] > 0 || totals[2] > 0 || files > MAX_REPORT_FILES;\n    }\n\n    private static void count(Path file, String token, String label, List<String> outputs) {', '        return totals[1] > 0 || totals[2] > 0 || files > MAX_REPORT_FILES;\n    }\n\n    /** Read only the original bounded suite header; this is not a full report validation. */\n    private static void addTestSuiteCounts(XMLInputFactory factory, Path file, long[] totals) throws IOException {\n        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {\n            throw new IOException("test report is not a regular file");\n        }\n        try (InputStream input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {\n            XMLStreamReader reader = factory.createXMLStreamReader(new ByteArrayInputStream(input.readNBytes(8192)));\n            try {\n                while (reader.hasNext()) {\n                    int event = reader.next();\n                    if (event == XMLStreamConstants.DTD) {\n                        throw new IOException("test report DTD refused");\n                    }\n                    if (event == XMLStreamConstants.START_ELEMENT) {\n                        if (!"testsuite".equals(reader.getLocalName())) {\n                            throw new IOException("unexpected test report root");\n                        }\n                        for (int i = 0; i < TEST_COUNTERS.size(); i++) {\n                            String counter = TEST_COUNTERS.get(i);\n                            String value = reader.getAttributeValue(null, counter);\n                            totals[i] = Math.addExact(totals[i], testCounter(value, "skipped".equals(counter)));\n                        }\n                        return;\n                    }\n                }\n                throw new IOException("missing test report root");\n            } finally {\n                reader.close();\n            }\n        } catch (XMLStreamException invalid) {\n            throw new IOException("invalid test report header", invalid);\n        }\n    }\n\n    private static long testCounter(String value, boolean optional) throws IOException {\n        if (value == null && optional) {\n            return 0;\n        }\n        if (value == null || value.isEmpty() || !value.chars().allMatch(c -> c >= \'0\' && c <= \'9\')) {\n            throw new IOException("invalid test report counter");\n        }\n        return Long.parseLong(value);\n    }\n\n    private static void count(Path file, String token, String label, List<String> outputs) {')]

def apply(raw):
    digest = hashlib.sha256(raw).hexdigest()
    if digest == POST:
        return raw
    if digest != PRE:
        raise ValueError("test-header preimage drift")
    source = raw.decode("utf-8")
    for old, new in ATOMS:
        if source.count(old) != 1:
            raise ValueError("nonunique test-header atom")
        source = source.replace(old, new, 1)
    result = source.encode("utf-8")
    if hashlib.sha256(result).hexdigest() != POST:
        raise ValueError("test-header postimage drift")
    return result

if __name__ == "__main__":
    source, output = map(pathlib.Path, sys.argv[1:3])
    output.write_bytes(apply(source.read_bytes()))
