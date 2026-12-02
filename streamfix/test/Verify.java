import java.io.*;
import java.util.*;
import java.util.zip.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.*;

/** Type-checks every method of the given classes with ASM's SimpleVerifier, resolving the class
 *  hierarchy from the jar itself (classes it can't see, like android.*, are treated leniently). */
public class Verify {
    static Map<String, ClassNode> hier = new HashMap<>();
    static ZipFile jar;

    static ClassNode node(String name) {
        if (hier.containsKey(name)) return hier.get(name);
        ClassNode cn = null;
        try {
            ZipEntry e = jar.getEntry(name + ".class");
            if (e != null) { cn = new ClassNode(); new ClassReader(jar.getInputStream(e)).accept(cn, ClassReader.SKIP_CODE); }
            else {
                InputStream in = ClassLoader.getSystemResourceAsStream(name + ".class");
                if (in != null) { cn = new ClassNode(); new ClassReader(in).accept(cn, ClassReader.SKIP_CODE); }
            }
        } catch (IOException ex) { throw new RuntimeException(ex); }
        hier.put(name, cn);
        return cn;
    }

    static class V extends SimpleVerifier {
        V() { super(Opcodes.ASM9, null, null, null, false); }
        @Override protected boolean isInterface(Type t) { ClassNode n = node(t.getInternalName()); return n != null && (n.access & Opcodes.ACC_INTERFACE) != 0; }
        @Override protected Type getSuperClass(Type t) { ClassNode n = node(t.getInternalName()); return n == null || n.superName == null ? null : Type.getObjectType(n.superName); }
        @Override protected boolean isAssignableFrom(Type a, Type b) {
            if (a == null || b == null) return a == b;
            if (a.equals(b)) return true;
            if (a.getSort() != Type.OBJECT && a.getSort() != Type.ARRAY) return false;
            if (b.getSort() != Type.OBJECT && b.getSort() != Type.ARRAY) return false;
            if (a.getSort() == Type.OBJECT && a.getInternalName().equals("java/lang/Object")) return true;
            if (a.getSort() == Type.ARRAY) {
                if (b.getSort() != Type.ARRAY) return false;
                Type ea = a.getElementType(), eb = b.getElementType();
                if (a.getDimensions() != b.getDimensions()) return a.getDimensions() < b.getDimensions() && ea.getInternalName().equals("java/lang/Object");
                if (ea.getSort() != Type.OBJECT || eb.getSort() != Type.OBJECT) return ea.equals(eb);
                return isAssignableFrom(ea, eb);
            }
            if (b.getSort() == Type.ARRAY) {
                String n = a.getInternalName();
                return n.equals("java/lang/Cloneable") || n.equals("java/io/Serializable");
            }
            if (node(a.getInternalName()) == null || isUnknownChain(b)) return true; // can't see it: lenient
            return subtype(b.getInternalName(), a.getInternalName());
        }
        boolean isUnknownChain(Type b) {
            String n = b.getInternalName();
            while (n != null) { ClassNode c = node(n); if (c == null) return !n.equals("java/lang/Object"); n = c.superName; }
            return false;
        }
        boolean subtype(String b, String a) {
            if (b == null) return false;
            if (b.equals(a)) return true;
            ClassNode c = node(b);
            if (c == null) return true;
            for (Object i : c.interfaces) if (subtype((String) i, a)) return true;
            return subtype(c.superName, a);
        }
        @Override protected boolean isSubTypeOf(BasicValue value, BasicValue expected) {
            Type e = expected.getType(), t = value.getType();
            if (e == null || t == null) return e == t;
            if (e.getSort() == Type.OBJECT || e.getSort() == Type.ARRAY) {
                if (t.getSort() != Type.OBJECT && t.getSort() != Type.ARRAY) return false;
                if (t.getSort() == Type.OBJECT && t.getInternalName().equals("null")) return true;
                if (e.getSort() == Type.OBJECT && isInterface(e)) return true; // like the JVM and ART: interfaces checked at call time
                return isAssignableFrom(e, t);
            }
            return t.equals(e);
        }
        @Override protected Class<?> getClass(Type t) { throw new UnsupportedOperationException("getClass " + t); }
    }

    public static void main(String[] a) throws Exception {
        jar = new ZipFile(a[0]);
        int bad = 0, methods = 0;
        for (int k = 1; k < a.length; k++) {
            ClassNode cn = new ClassNode();
            new ClassReader(jar.getInputStream(jar.getEntry(a[k].replace('.', '/') + ".class"))).accept(cn, 0);
            for (MethodNode m : cn.methods) {
                if (m.instructions.size() == 0) continue;
                methods++;
                try { new Analyzer<>(new V()).analyze(cn.name, m); }
                catch (AnalyzerException e) { bad++; System.out.println("FAIL " + cn.name + "." + m.name + m.desc + ": " + e.getMessage()); if (System.getenv("TRACE") != null) { Throwable c = e.getCause(); if (c != null) for (StackTraceElement st : c.getStackTrace()) if (st.getClassName().contains("objectweb") || st.getClassName().contains("Verify")) System.out.println("   at " + st); } }
            }
        }
        System.out.println(methods + " methods checked, " + bad + " failures");
    }
}
