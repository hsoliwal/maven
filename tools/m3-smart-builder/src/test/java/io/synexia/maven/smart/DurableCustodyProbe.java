// SPDX-License-Identifier: Apache-2.0
package io.synexia.maven.smart;

import com.synexia.ai.m3.M3LlmInvocationLedger;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class DurableCustodyProbe {
    private static final String TASK = "resolve atom only";
    private static int checks;
    @FunctionalInterface interface Action { void run() throws Exception; }
    private static void check(boolean b, String message) { if (!b) throw new AssertionError(message); checks++; }
    private static void refused(Action a) throws Exception {
        try { a.run(); throw new AssertionError("expected IOException"); }
        catch (IOException expected) { checks++; }
    }
    private static String key(String work) throws Exception { return DurableObservedMavenReceiver.sha(work.getBytes(StandardCharsets.UTF_8)); }
    private static String uncheckedKey(String work) {
        try { return key(work); } catch(Exception e) { throw new AssertionError(e); }
    }
    private static Path write(Path p, String s) throws IOException { Files.writeString(p,s); return p; }
    private record Setup(Path dir, Path bin, MavenInvocationObservation observation,
                         MavenInvocationObservation.Roots admitted, M3LlmInvocationLedger ledger) {
        long launches() throws IOException { Path p = Path.of(bin+".launch"); return Files.exists(p) ? Files.readAllLines(p).size() : 0; }
        String packet(String work) throws Exception {
            return Files.readAllLines(dir.resolve("ledger").resolve(key(work)+".claim")).stream()
                    .filter(s->s.startsWith("packet=")).findFirst().orElseThrow().substring(7);
        }
        DurableObservedMavenReceiver host(String run, int credits) throws Exception {
            return new DurableObservedMavenReceiver(run, observation, admitted, ledger, residues(), Instant.now().plusSeconds(30), credits, Clock.systemUTC());
        }
        M3LlmInvocationGate.Candidate baseline() throws Exception {
            String provider=ObservedMavenReceiver.providerId(admitted);
            var g=new M3LlmInvocationGate("durable",ObservedMavenReceiver.binding(admitted),residues(),
                Map.of(provider,(M3LlmInvocationGate.Transport) request -> McpAdviser.propose(observation.provider(), request.user())),Instant.now().plusSeconds(30),1,Clock.systemUTC());
            return g.invoke(g.rootPermit(),ObservedMavenReceiver.require(observation,admitted),"r",provider,TASK);
        }
    }
    private static Map<String,M3LlmInvocationGate.Residue> residues() throws Exception {
        return Map.of("r",new M3LlmInvocationGate.Residue("src/A.java","atom",M3LlmInvocationGate.Operation.REPAIR_CANDIDATE,key(TASK)));
    }
    private static Setup setup(Path dir, Path jar, String bin, boolean init) throws Exception {
        dir=dir.toAbsolutePath(); Path src=dir.resolve("src"); Path b=dir.resolve(bin);
        if(init){Files.createDirectories(src); write(src.resolve("A.java"),"class A {}\n"); write(b,"fixture"); write(dir.resolve("model"),"fixture-model");
            for(String leaf:new String[]{"policy","plan","inventory","contract","pattern"}) write(dir.resolve(leaf),leaf);}
        var ev=new MavenInvocationObservation.Evidence(dir.resolve("policy"),dir.resolve("plan"),dir.resolve("inventory"),dir.resolve("contract"),dir.resolve("pattern"));
        var cfg=new McpAdviser.Config(jar,"cli",b,dir.resolve("model"),12);
        var o=new MavenInvocationObservation(dir,src,ev,cfg,Files.size(jar)+Files.size(b)+Files.size(dir.resolve("model")));
        return new Setup(dir,b,o,o.observe(),new M3LlmInvocationLedger(dir.resolve("ledger")));
    }
    private static void await(Path p) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        while(Files.notExists(p)&&System.nanoTime()<deadline)Thread.sleep(5);
        if(Files.notExists(p)) throw new AssertionError("fixture marker missing");
    }
    private static void run(Path root, Path jar) throws Exception {
        var base=setup(root.resolve("baseline"),jar,"bin",true);
        refused(base::baseline); refused(base::baseline);
        check(base.launches()==0,"old gate callback without durable authority never launches");
        var s=setup(root.resolve("success"),jar,"bin",true);
        var h=s.host("durable",3);
        var a=h.invoke(h.rootPermit(),key("work"),"r",TASK);
        check(a.workKey().equals(key("work")),"stable host key");
        check(a.packetRoot().equals(a.candidate().requestSha256()),"exact role digest bound");
        check(a.candidate().provider().equals("local.sha256."+s.admitted.provider()),"provider root bound");
        check(!a.candidate().mutationAuthority()&&!a.candidate().promotionAuthority(),"candidate only");
        check(a.candidate().text().equals("candidate"),"real fixture result");
        var c=s.ledger.read(key("work"),a.packetRoot());
        check(!c.acquired()&&c.state()==M3LlmInvocationLedger.State.CANDIDATE,"durable custody state");
        check(new String(c.candidate().orElseThrow(),StandardCharsets.UTF_8).equals(a.candidate().text()),"exact bytes");
        refused(()->h.invoke(h.rootPermit(),key("work"),"r",TASK));
        var same=s.host("durable",1); refused(()->same.invoke(same.rootPermit(),key("work"),"r",TASK));
        var changed=s.host("other-run",1); refused(()->changed.invoke(changed.rootPermit(),key("work"),"r",TASK));
        check(s.launches()==1,"same/restart/different packet no replay");
        var parent=s.host("new-work",2);
        var child=parent.delegate(parent.rootPermit(),Set.of("r"),Instant.now().plusSeconds(15),1);
        var b=parent.invoke(child,key("distinct"),"r",TASK);
        check(b.candidate().text().equals("candidate")&&s.launches()==2,"explicit new work allowed through child permit");
        // Provider drift prior to claim: no child or new claim; no authorization minted from observed bytes.
        var stale=s.host("stale",1); write(s.dir.resolve("model"),"changed-model");
        refused(()->stale.invoke(stale.rootPermit(),key("stale"),"r",TASK));
        check(s.launches()==2,"drift refused before egress");
        check(Files.notExists(s.dir.resolve("ledger").resolve(key("stale")+".claim")),"no claim before valid observation");
        write(s.dir.resolve("model"),"fixture-model");
        // Exact unresolved claim pre-created with identical role digest (simulates interrupted previous attempt).
        check(s.ledger.claim(key("unresolved"),a.packetRoot()).acquired(),"unresolved claim fixture");
        var restart=s.host("durable",1); refused(()->restart.invoke(restart.rootPermit(),key("unresolved"),"r",TASK));
        check(s.ledger.read(key("unresolved"),a.packetRoot()).state()==M3LlmInvocationLedger.State.UNKNOWN,"unresolved remains unknown");
        check(s.launches()==2,"unknown never replayed");
        // Separately admitted changed provider is still the same logical work key: no fallback retry.
        write(s.dir.resolve("model"),"fixture-model-v2");
        var newProvider=setup(s.dir,jar,"bin",false);
        check(!newProvider.admitted.provider().equals(s.admitted.provider()),"changed provider root");
        var fallback=newProvider.host("durable",1);
        refused(()->fallback.invoke(fallback.rootPermit(),key("work"),"r",TASK));
        check(s.launches()==2,"newly admitted provider cannot resend same work");
        var fail=setup(root.resolve("fail"),jar,"fail-bin",true);var f=fail.host("fail",1);
        refused(()->f.invoke(f.rootPermit(),key("fail"),"r",TASK));
        var fc=fail.ledger.read(key("fail"),fail.packet("fail"));
        check(fc.state()==M3LlmInvocationLedger.State.FAILED&&fc.candidate().isEmpty(),"failure terminal no candidate");
        var f2=fail.host("fail",1);refused(()->f2.invoke(f2.rootPermit(),key("fail"),"r",TASK));
        check(fail.launches()==1,"failed no replay");
        for(String mode:new String[]{"revoke","drift"}) {
            var w=setup(root.resolve(mode),jar,"wait-bin",true);var wh=w.host(mode,1);
            try(var ex=Executors.newSingleThreadExecutor()) {
                var future=ex.submit(()->{try{wh.invoke(wh.rootPermit(),key(mode),"r",TASK);return false;}catch(IOException expected){return true;}});
                await(Path.of(w.bin+".request"));
                // Forced claim exists before provider receives prompt bytes.
                check(w.ledger.read(key(mode),w.packet(mode)).state()==M3LlmInvocationLedger.State.UNKNOWN,"claim before egress");
                if(mode.equals("revoke")) wh.revoke(wh.rootPermit()); else write(w.dir.resolve("contract"),"changed");
                write(Path.of(w.bin+".release"),"release");
                check(future.get(15,TimeUnit.SECONDS),"in-flight refusal");
            }
            var result=w.ledger.read(key(mode),w.packet(mode));
            check(result.state()==M3LlmInvocationLedger.State.FAILED&&result.candidate().isEmpty(),"in-flight failure no candidate");
            check(w.launches()==1,"one actual fixture launch");
        }
        var cancel=setup(root.resolve("cancel"),jar,"wait-bin",true); var ch=cancel.host("cancel",1);
        var stopped=new java.util.concurrent.atomic.AtomicBoolean();
        var worker=new Thread(()->{
            try { ch.invoke(ch.rootPermit(),uncheckedKey("cancel"),"r",TASK); }
            catch(Exception expected) { stopped.set(Thread.currentThread().isInterrupted()); }
        });
        worker.start(); await(Path.of(cancel.bin+".request")); worker.interrupt(); worker.join(15000);
        check(!worker.isAlive()&&stopped.get(),"interrupt preserved, no candidate returned");
        var cc=cancel.ledger.read(key("cancel"),cancel.packet("cancel"));
        check(cc.state()==M3LlmInvocationLedger.State.CANCELLED&&cc.candidate().isEmpty(),"cancelled terminal");
        check(cancel.launches()==1,"cancel no duplicate child");
        long pid=Long.parseLong(Files.readString(Path.of(cancel.bin+".pid")));
        check(ProcessHandle.of(pid).map(p->!p.isAlive()).orElse(true),"owned child retired");
        var limited=setup(root.resolve("bounded"),jar,"bin",true);
        var small=new M3LlmInvocationLedger(limited.dir.resolve("ledger"),3);
        var lh=new DurableObservedMavenReceiver("bounded",limited.observation,limited.admitted,small,residues(),Instant.now().plusSeconds(30),1,Clock.systemUTC());
        refused(()->lh.invoke(lh.rootPermit(),key("bounded"),"r",TASK));
        check(small.read(key("bounded"),limited.packet("bounded")).state()==M3LlmInvocationLedger.State.FAILED,"oversize response not stored");
        check(limited.launches()==1,"bounded actual fixture");
        check(base.launches()+s.launches()+fail.launches()+2+cancel.launches()+limited.launches()==7,"total actual fixture launch count");
        System.out.println("DURABLE_OBSERVED_CUSTODY PASS checks="+checks+" real_child_launches=7");
    }
    public static void main(String[] args) throws Exception {
        Path root=Path.of(args[1]).toAbsolutePath(),jar=Path.of(args[2]).toAbsolutePath();
        switch(args[0]) {
            case "suite" -> run(root,jar);
            case "init" -> setup(root,jar,"bin",true);
            case "race" -> {
                var s=setup(root,jar,"bin",false);var h=s.host("race",1);
                try { h.invoke(h.rootPermit(),key("race"),"r",TASK);System.out.println("WIN"); }
                catch(IOException expected){System.out.println("REFUSED");}
            }
            case "crash" -> {
                var s=setup(root,jar,"bin",false);check(s.ledger.claim(key("crash"),"a".repeat(64)).acquired(),"claim before halt");
                Runtime.getRuntime().halt(23);
            }
            case "restart" -> {
                var s=setup(root,jar,"bin",false);var h=s.host("crash",1);
                refused(()->h.invoke(h.rootPermit(),key("crash"),"r",TASK));
                check(s.ledger.read(key("crash"),"a".repeat(64)).state()==M3LlmInvocationLedger.State.UNKNOWN,"unknown after actual halt");
                check(s.launches()==0,"no child after restart");System.out.println("CRASH_RESTART PASS checks="+checks);
            }
            default -> throw new IllegalArgumentException("test mode");
        }
    }
}
