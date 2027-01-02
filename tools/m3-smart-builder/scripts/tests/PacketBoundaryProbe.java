// SPDX-License-Identifier: Apache-2.0
package io.synexia.maven.smart.canon;

import java.nio.file.Path;
import java.util.List;

/** Actual parser and selector probe; no substituted parser or test doubles. */
public final class PacketBoundaryProbe {
    public static void main(String[] args) throws Exception {
        Packet packet = new Packet(Path.of(args[0]));
        Git git = new Git(Path.of(args[1]));
        List<String> actual = git.files(packet.targetFiles, packet.targetDirs);
        System.out.println("PARSED " + packet.targetFiles);
        System.out.println("SELECTED " + actual);
        System.out.println("IN_SCOPE " + packet.inScope(args[2]));
        for (String path : packet.targetFiles) System.out.println("TARGET\t" + path);
        for (String path : actual) System.out.println("SELECTED\t" + path);
        if (packet.inScope(args[2]) && actual.equals(List.of(args[2]))) {
            System.out.println("EXACT");
        } else {
            System.out.println("NOT_EXACT");
        }
    }
}
