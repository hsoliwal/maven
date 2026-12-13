// SPDX-License-Identifier: Apache-2.0
package io.synexia.maven.smart;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
/** Five existing direct, pinned and CLI routes; actual harmless MCP modular fixture. */
public final class RawDispatchProbe {
    private static int checks;
    @FunctionalInterface interface Call { String run() throws Exception; }
    private static void check(boolean yes, String what) { if (!yes) throw new AssertionError(what); checks++; }
    private static long launches(Path b) throws IOException {
        Path mark=Path.of(b+".launch"); return Files.exists(mark)?Files.readAllLines(mark).size():0;
    }
    private static void test(boolean baseline, Path b, Call call) throws Exception {
        long before=launches(b);
        try { String result=call.run(); check(baseline && "candidate".equals(result), "raw call returned candidate"); }
        catch(IOException e) { check(!baseline && e.getMessage().contains("MOP_HOLD"), "explicit raw refusal"); }
        check(launches(b)==before+(baseline?1:0),"actual child count per raw route");
    }
    public static void main(String[] args) throws Exception {
        boolean baseline=args[0].equals("base"); Path root=Path.of(args[1]).toAbsolutePath(); Files.createDirectories(root);
        Path jar=Path.of(args[2]).toAbsolutePath(), b=Files.writeString(root.resolve("bin"),"fixture"), model=Files.writeString(root.resolve("model"),"fixture");
        var cfg=new McpAdviser.Config(jar,"cli",b,model,8);
        var opts=Map.of("--model-url","https://fixture.invalid/model", "--model-sha256","a".repeat(64),"--model-cache-dir",root.toString(),"--model-bytes","7");
        test(baseline,b,()->McpAdviser.propose(cfg,"task"));
        test(baseline,b,()->McpAdviser.proposeWithin(cfg,"system","task",System.nanoTime()+8_000_000_000L));
        test(baseline,b,()->McpAdviser.proposePinnedModel(jar,"cli",b,opts,8,"task"));
        test(baseline,b,()->McpAdviser.proposePinnedModelWithin(jar,"cli",b,opts,8,"system","task",System.nanoTime()+8_000_000_000L));
        long before=launches(b);
        var cli=new ProcessBuilder(List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-cp",System.getProperty("java.class.path"),McpAdviser.class.getName(),"--module-jar",jar.toString(),"--backend","cli","--binary",b.toString(),"--model",model.toString(),"--timeout-seconds","8")).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            try (var out = cli.getOutputStream()) {
                out.write("task".getBytes(StandardCharsets.UTF_8));
            } catch (IOException refusedEarly) {
                // The refusing child may close stdin before the buffered stream flushes.
                if (baseline) {
                    throw refusedEarly;
                }
            }
            check(cli.waitFor(15,TimeUnit.SECONDS),"CLI terminated");
            String text=new String(cli.getInputStream().readAllBytes(),StandardCharsets.UTF_8);
            check(cli.exitValue()==(baseline?0:1),"CLI exit");
            check(text.equals(baseline?"candidate":""),"CLI output");
        } finally { if(cli.isAlive())cli.destroyForcibly(); }
        check(launches(b)==before+(baseline?1:0),"CLI physical launch count");
        check(launches(b)==(baseline?5:0),"aggregate raw launches");
        System.out.println("RAW_DISPATCH "+args[0]+" checks="+checks+" actual_fixture_launches="+launches(b));
    }
}
