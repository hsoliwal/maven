// SPDX-License-Identifier: Apache-2.0
package io.synexia.chromellm.standalone;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
/** Real local MCP child fixture; no model, native library, downloads or network. */
public final class StandaloneMain {
    private StandaloneMain() { }
    public static void main(String[] args) throws IOException, InterruptedException {
        Path bin = null;
        for (int i=0; i+1<args.length; i++)
            if (args[i].equals("--llama-bin") || args[i].equals("--jni-lib")) bin=Path.of(args[i+1]);
        if (bin==null) throw new IOException("missing fixture marker");
        String stem=bin.toString();
        Files.writeString(Path.of(stem+".launch"),"launch\n",StandardOpenOption.CREATE,StandardOpenOption.APPEND);
        Files.writeString(Path.of(stem+".pid"),Long.toString(ProcessHandle.current().pid()));
        Files.writeString(Path.of(stem+".argv"),String.join("\n",args));
        try(var reader=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8))) {
            if(reader.readLine()==null) throw new IOException("missing initialize");
            System.out.println("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-06-18\"}}");
            if(reader.readLine()==null) throw new IOException("missing notification");
            String request=reader.readLine();
            if(request==null) throw new IOException("missing request");
            Files.writeString(Path.of(stem+".request"),request,StandardCharsets.UTF_8);
            String mode=bin.getFileName().toString();
            if (mode.startsWith("slow")) Thread.sleep(3500);
            if (mode.startsWith("wait")) {
                long end=System.nanoTime()+8_000_000_000L;
                while(Files.notExists(Path.of(stem+".release")) && end-System.nanoTime()>0) Thread.sleep(10);
                if(Files.notExists(Path.of(stem+".release"))) throw new IOException("fixture wait timeout");
            }
            if(mode.startsWith("fail")) {
                System.out.println("{\"jsonrpc\":\"2.0\",\"id\":2,\"error\":{\"code\":-32000,\"message\":\"fixture\"}}");
            } else {
                System.out.println("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"isError\":false,\"content\":[{\"type\":\"text\",\"text\":\"candidate\"}]}}");
            }
        }
    }
}
