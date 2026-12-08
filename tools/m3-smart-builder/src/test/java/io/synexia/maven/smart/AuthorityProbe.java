// SPDX-License-Identifier: Apache-2.0
package io.synexia.maven.smart;
import com.synexia.ai.m3.M3LlmInvocationLedger;
import java.io.IOException;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
/** Trusted-host fixture only: one-use authority and actual record/packet/provider. */
public final class AuthorityProbe {
    private static int checks;
    @FunctionalInterface interface Call { void run() throws Exception; }
    private static void check(boolean yes,String what){if(!yes)throw new AssertionError(what);checks++;}
    private static void refused(Call c)throws Exception {try{c.run();throw new AssertionError("expected refusal");}catch(IOException expected){checks++;}}
    private static String hash(String s)throws Exception{return DurableObservedMavenReceiver.sha(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
    private static Path write(Path p,String s)throws IOException{return Files.writeString(p,s);}
    public static void main(String[] args)throws Exception{
        Path d=Path.of(args[0]).toAbsolutePath(),jar=Path.of(args[1]).toAbsolutePath(),src=d.resolve("src");Files.createDirectories(src);
        Path bin=write(d.resolve("bin"),"fixture"),model=write(d.resolve("model"),"model");write(src.resolve("A.java"),"class A {}\n");
        var ev=new MavenInvocationObservation.Evidence(write(d.resolve("policy"),"policy"),write(d.resolve("plan"),"plan"),write(d.resolve("inventory"),"inventory"),write(d.resolve("contract"),"contract"),write(d.resolve("pattern"),"pattern"));
        var observation=new MavenInvocationObservation(d,src,ev,new McpAdviser.Config(jar,"cli",bin,model,10),Files.size(jar)+Files.size(bin)+Files.size(model));
        var roots=observation.observe();var binding=ObservedMavenReceiver.binding(roots);String provider=ObservedMavenReceiver.providerId(roots),task="atom";
        var ledger=new M3LlmInvocationLedger(d.resolve("ledger"));
        check(MavenDispatchAuthority.class.getConstructors().length==0,"no public token constructor");
        check(Modifier.isFinal(MavenDispatchAuthority.class.getModifiers()),"no subclass mint");
        refused(()->McpAdviser.proposeAdmitted(null));
        var g=new M3LlmInvocationGate("authority",binding,Map.of("r",new M3LlmInvocationGate.Residue("src/A.java","atom",M3LlmInvocationGate.Operation.REPAIR_CANDIDATE,hash(task))),Map.of(provider,(M3LlmInvocationGate.DeadlineTransport)(request,window)->{
            String packet=DurableObservedMavenReceiver.roles(request.system(),request.user());
            var wrong=ledger.claim(hash("wrong"),hash("wrong-packet"));
            var bad=new MavenDispatchAuthority(observation,roots,request,window,ledger,wrong);
            refused(()->McpAdviser.proposeAdmitted(bad)); refused(()->McpAdviser.proposeAdmitted(bad));
            var acquired=ledger.claim(hash("winner"),packet);
            var readOnly=ledger.read(hash("winner"),packet);
            refused(()->McpAdviser.proposeAdmitted(new MavenDispatchAuthority(observation,roots,request,window,ledger,readOnly)));
            var mismatched=new M3LlmInvocationGate.Request(request.invocationId(),request.permitId(),request.parentPermitId(),"local.sha256."+"b".repeat(64),request.residueId(),request.binding(),request.residue(),request.system(),request.user());
            refused(()->McpAdviser.proposeAdmitted(new MavenDispatchAuthority(observation,roots,mismatched,window,ledger,acquired)));
            var elapsed=new M3LlmInvocationGate.GrantWindow(System.nanoTime()-2_000_000_000L,Duration.ofSeconds(1));
            refused(()->McpAdviser.proposeAdmitted(new MavenDispatchAuthority(observation,roots,request,elapsed,ledger,acquired)));
            var otherLedger=new M3LlmInvocationLedger(d.resolve("other-ledger"));
            refused(()->McpAdviser.proposeAdmitted(new MavenDispatchAuthority(observation,roots,request,window,otherLedger,acquired)));
            var terminal=ledger.claim(hash("terminal"),packet);terminal.fail("TEST_TERMINAL");
            refused(()->McpAdviser.proposeAdmitted(new MavenDispatchAuthority(observation,roots,request,window,ledger,terminal)));
            write(src.resolve("A.java"),"class B {}\n");
            refused(()->McpAdviser.proposeAdmitted(new MavenDispatchAuthority(observation,roots,request,window,ledger,acquired)));
            write(src.resolve("A.java"),"class A {}\n");
            check(Files.notExists(Path.of(bin+".launch")),"no pre-admission fixture launches");
            var authority=new MavenDispatchAuthority(observation,roots,request,window,ledger,acquired);
            var cross=new AtomicReference<Throwable>();Thread worker=new Thread(()->{try{McpAdviser.proposeAdmitted(authority);cross.set(new AssertionError("foreign thread admitted"));}catch(Throwable t){cross.set(t);}});worker.start();worker.join(5000);
            check(!worker.isAlive()&&cross.get() instanceof IOException,"foreign thread refused");
            check(Files.notExists(Path.of(bin+".launch")),"foreign no launch");
            String response=McpAdviser.proposeAdmitted(authority); check(response.equals("candidate"),"admitted result");
            refused(()->McpAdviser.proposeAdmitted(authority));
            refused(()->McpAdviser.proposeAdmitted(new MavenDispatchAuthority(observation,roots,request,window,ledger,acquired)));
            check(Files.readAllLines(Path.of(bin+".launch")).size()==1,"exactly one launch");
            acquired.complete(response.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return response;
        }),Instant.now().plusSeconds(30),1,Clock.systemUTC());
        var result=g.invoke(g.rootPermit(),binding,"r",provider,task);
        check(result.text().equals("candidate")&&!result.promotionAuthority(),"candidate-only");
        check(ledger.read(hash("winner"),result.requestSha256()).state()==M3LlmInvocationLedger.State.CANDIDATE,"exact packet custody");
        System.out.println("AUTHORITY PASS checks="+checks+" actual_fixture_launches=1");
    }
}
