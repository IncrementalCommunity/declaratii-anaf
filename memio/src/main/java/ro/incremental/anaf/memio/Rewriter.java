/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.memio;

import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.*;

/**
 * Rewrites ANAF's compiled classes so their file access goes through {@link MemIO} (JDK ClassFile API).
 *
 * <ul>
 *   <li>new java.io.FileOutputStream / FileInputStream / FileReader / FileWriter become the Mem* subclasses;</li>
 *   <li>File.exists, isFile, isDirectory, length, delete, deleteOnExit, mkdir(s), createNewFile, renameTo, list,
 *       listFiles become MemIO.file_*(File, ...);</li>
 *   <li>SAXParser.parse(String|File, DefaultHandler) and DocumentBuilder.parse(File|String) become MemIO's;</li>
 *   <li>iText's PdfFileSpecification.fileEmbedded(writer, path, name, null) gets the bytes of an in-memory path.</li>
 * </ul>
 *
 * Paths outside MemIO.ROOT keep going to the disk, so a rewritten class behaves as before for real files. A class
 * that reaches files any other way (RandomAccessFile, java.nio.file, iText's PdfReader(String), ...) is reported in
 * {@link Outcome#unsupported()}, and its version is run with real files instead.
 *
 * ANAF's classes are Java 5 and 6 (class file versions 49 and 50); stack maps are dropped, which those versions allow.
 * A newer class is left alone and reported unsupported.
 */
public final class Rewriter {

    private Rewriter() {
    }

    public record Outcome(byte[] bytes, boolean changed, Set<String> unsupported) {
    }

    private static final Map<String, ClassDesc> NEW = Map.of(
            "java/io/FileOutputStream", ClassDesc.of(MemFileOutputStream.class.getName()),
            "java/io/FileInputStream", ClassDesc.of(MemFileInputStream.class.getName()),
            "java/io/FileReader", ClassDesc.of(MemFileReader.class.getName()),
            "java/io/FileWriter", ClassDesc.of(MemFileWriter.class.getName()));

    private static final ClassDesc MEMIO = ClassDesc.of(MemIO.class.getName());
    private static final ClassDesc MEMITEXT = ClassDesc.of("ro.incremental.anaf.memio.MemItext");
    private static final String FILE_EMBEDDED =
            "(Lcom/itextpdf/text/pdf/PdfWriter;Ljava/lang/String;Ljava/lang/String;[B)Lcom/itextpdf/text/pdf/PdfFileSpecification;";

    /** File's instance methods that are redirected, by name and descriptor. */
    private static final Set<String> FILE_METHODS = Set.of(
            "exists()Z", "isFile()Z", "isDirectory()Z", "length()J", "delete()Z", "deleteOnExit()V", "mkdir()Z",
            "mkdirs()Z", "createNewFile()Z", "renameTo(Ljava/io/File;)Z", "list()[Ljava/lang/String;",
            "list(Ljava/io/FilenameFilter;)[Ljava/lang/String;", "listFiles()[Ljava/io/File;",
            "listFiles(Ljava/io/FilenameFilter;)[Ljava/io/File;", "listFiles(Ljava/io/FileFilter;)[Ljava/io/File;");

    private static final Map<String, String> PARSERS = Map.of(
            "javax/xml/parsers/SAXParser.parse(Ljava/lang/String;Lorg/xml/sax/helpers/DefaultHandler;)V", "saxParse",
            "javax/xml/parsers/SAXParser.parse(Ljava/io/File;Lorg/xml/sax/helpers/DefaultHandler;)V", "saxParse",
            "javax/xml/parsers/DocumentBuilder.parse(Ljava/io/File;)Lorg/w3c/dom/Document;", "domParse",
            "javax/xml/parsers/DocumentBuilder.parse(Ljava/lang/String;)Lorg/w3c/dom/Document;", "domParse");

    /** File access the rewrite does not cover. */
    private static boolean unsupportedCall(String owner, String name, String type) {
        return owner.equals("java/io/RandomAccessFile")
                || owner.startsWith("java/nio/file/")
                || owner.equals("java/nio/channels/FileChannel")
                || (owner.equals("com/itextpdf/text/pdf/PdfReader") && name.equals("<init>")
                        && (type.startsWith("(Ljava/lang/String;") || type.startsWith("(Ljava/net/URL;")))
                || (owner.equals("com/itextpdf/text/pdf/RandomAccessFileOrArray") && name.equals("<init>")
                        && type.startsWith("(Ljava/lang/String;"))
                || (owner.equals("com/itextpdf/text/Image") && name.equals("getInstance") && type.startsWith("(Ljava/lang/String;"))
                || (owner.equals("javax/xml/parsers/SAXParser") && name.equals("parse") && !type.contains("InputSource")
                        && !type.contains("InputStream") && !PARSERS.containsKey(owner + "." + name + type))
                || (owner.equals("javax/xml/parsers/DocumentBuilder") && name.equals("parse") && !type.contains("InputSource")
                        && !type.contains("InputStream") && !PARSERS.containsKey(owner + "." + name + type))
                || (owner.equals("com/itextpdf/text/pdf/PdfFileSpecification") && name.equals("fileEmbedded")
                        && !type.equals(FILE_EMBEDDED))
                || (NEW.containsKey(owner) && (name.equals("getChannel") || name.equals("getFD")));
    }

    public static Outcome rewrite(byte[] classBytes) {
        ClassFile cf = ClassFile.of(ClassFile.StackMapsOption.DROP_STACK_MAPS);
        ClassModel cm = cf.parse(classBytes);
        Set<String> unsupported = new TreeSet<>();
        String self = cm.thisClass().asInternalName();
        if (cm.majorVersion() > 50) {
            if (touchesFiles(cm)) unsupported.add(self + ": class file version " + cm.majorVersion());
            return new Outcome(classBytes, false, unsupported);
        }
        String superName = cm.superclass().map(c -> c.asInternalName()).orElse("");
        if (NEW.containsKey(superName)) {
            unsupported.add(self + ": extends " + superName);
            return new Outcome(classBytes, false, unsupported);
        }
        boolean[] changed = {false};
        CodeTransform ct = (b, e) -> {
            if (e instanceof NewObjectInstruction n && NEW.containsKey(n.className().asInternalName())) {
                b.new_(NEW.get(n.className().asInternalName()));
                changed[0] = true;
                return;
            }
            if (e instanceof InvokeInstruction i) {
                String owner = i.owner().asInternalName();
                String name = i.name().stringValue();
                String type = i.type().stringValue();
                if (unsupportedCall(owner, name, type)) unsupported.add(self + ": " + owner + "." + name + type);
                if (i.opcode() == Opcode.INVOKESPECIAL && name.equals("<init>") && NEW.containsKey(owner)) {
                    b.invokespecial(NEW.get(owner), "<init>", i.typeSymbol());
                    changed[0] = true;
                    return;
                }
                if (i.opcode() == Opcode.INVOKEVIRTUAL && owner.equals("java/io/File") && FILE_METHODS.contains(name + type)) {
                    b.invokestatic(MEMIO, "file_" + name, withReceiver(ClassDesc.of("java.io.File"), i.typeSymbol()));
                    changed[0] = true;
                    return;
                }
                if (i.opcode() == Opcode.INVOKESTATIC && owner.equals("com/itextpdf/text/pdf/PdfFileSpecification")
                        && name.equals("fileEmbedded") && type.equals(FILE_EMBEDDED)) {
                    b.invokestatic(MEMITEXT, "fileEmbedded", i.typeSymbol());
                    changed[0] = true;
                    return;
                }
                String parser = PARSERS.get(owner + "." + name + type);
                if (parser != null && (i.opcode() == Opcode.INVOKEVIRTUAL)) {
                    b.invokestatic(MEMIO, parser, withReceiver(ClassDesc.ofInternalName(owner), i.typeSymbol()));
                    changed[0] = true;
                    return;
                }
            }
            b.with(e);
        };
        byte[] out = cf.transformClass(cm, ClassTransform.transformingMethodBodies(ct));
        return changed[0] ? new Outcome(out, true, unsupported) : new Outcome(classBytes, false, unsupported);
    }

    private static boolean touchesFiles(ClassModel cm) {
        for (MethodModel m : cm.methods()) {
            Optional<CodeModel> code = m.code();
            if (code.isEmpty()) continue;
            for (CodeElement e : code.get()) {
                if (e instanceof NewObjectInstruction n && NEW.containsKey(n.className().asInternalName())) return true;
                if (e instanceof InvokeInstruction i && i.owner().asInternalName().equals("java/io/File")) return true;
            }
        }
        return false;
    }

    private static MethodTypeDesc withReceiver(ClassDesc receiver, MethodTypeDesc type) {
        return type.insertParameterTypes(0, receiver);
    }
}
