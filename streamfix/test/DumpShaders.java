package com.chq.fix;
/** Writes FrameGenGl's shaders to a folder (for glslangValidator and test/shader_test.py). */
public class DumpShaders { public static void main(String[] a) throws Exception {
  java.nio.file.Path d = java.nio.file.Paths.get(a[0]);
  java.nio.file.Files.write(d.resolve("vertex.vert"), ("#version 100\n" + FrameGenGl.VERTEX).getBytes());
  for (java.util.Map.Entry<String,String> e : FrameGenGl.fragmentShaders().entrySet()) {
    String s = e.getValue(); String v = "#version 100\n";
    java.nio.file.Files.write(d.resolve(e.getKey() + ".frag"), (v + s).getBytes());
  }
}}
