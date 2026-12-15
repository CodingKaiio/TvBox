package com.quick.tvbox.catvod.crawler;

import androidx.annotation.NonNull;

import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.DexFile;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction21c;
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction31c;
import com.android.tools.smali.dexlib2.iface.reference.StringReference;
import com.android.tools.smali.dexlib2.iface.value.EncodedValue;
import com.android.tools.smali.dexlib2.iface.value.StringEncodedValue;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction21c;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction31c;
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableStringReference;
import com.android.tools.smali.dexlib2.immutable.value.ImmutableStringEncodedValue;
import com.android.tools.smali.dexlib2.rewriter.DexRewriter;
import com.android.tools.smali.dexlib2.rewriter.EncodedValueRewriter;
import com.android.tools.smali.dexlib2.rewriter.InstructionRewriter;
import com.android.tools.smali.dexlib2.rewriter.Rewriter;
import com.android.tools.smali.dexlib2.rewriter.RewriterModule;
import com.android.tools.smali.dexlib2.rewriter.Rewriters;
import com.android.tools.smali.dexlib2.writer.io.MemoryDataStore;
import com.android.tools.smali.dexlib2.writer.pool.DexPool;
import com.quick.tvbox.util.MD5;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * 动态重映射外部第三方爬虫 JAR (csp.jar / jsapi.jar) 中的 DEX 包描述符与反射类名常量：
 * - com.github.catvod.** -> com.quick.tvbox.catvod.**
 * - com.whl.quickjs.**   -> com.quick.tvbox.quickjs.**
 * - com.github.tvbox.osc.** -> com.quick.tvbox.**
 * 保持原始下载 JAR 文件不变（不影响 MD5 缓存校验），输出只读重映射缓存 JAR 供 DexClassLoader 加载。
 */
public final class DexPackageRemapper {

    private static final String OLD_QUICKJS_DESC = "Lcom/whl/quickjs/";
    private static final String NEW_QUICKJS_DESC = "Lcom/quick/tvbox/quickjs/";

    private DexPackageRemapper() {
    }

    public static String remapJarIfNeeded(String rawJarPath, File parentCacheDir) {
        if (rawJarPath == null || rawJarPath.isEmpty()) {
            return rawJarPath;
        }
        File rawJar = new File(rawJarPath);
        if (!rawJar.exists() || !rawJar.isFile()) {
            return rawJarPath;
        }
        try {
            File remapDir = new File(parentCacheDir, "remap");
            if (!remapDir.exists()) {
                remapDir.mkdirs();
            }
            String fileMd5 = MD5.getFileMd5(rawJar);
            if (fileMd5 == null || fileMd5.isEmpty()) {
                fileMd5 = String.valueOf(rawJar.lastModified()) + "_" + rawJar.length();
            }
            File remappedJar = new File(remapDir, rawJar.getName() + "_qjs_" + fileMd5 + ".jar");
            if (remappedJar.exists() && remappedJar.length() > 0) {
                remappedJar.setReadOnly();
                return remappedJar.getAbsolutePath();
            }

            File tmpJar = new File(remapDir, remappedJar.getName() + ".tmp");
            if (tmpJar.exists()) {
                tmpJar.delete();
            }

            boolean hasDex = false;
            try (ZipFile zipFile = new ZipFile(rawJar);
                 ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(tmpJar))) {
                Enumeration<? extends ZipEntry> entries = zipFile.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    ZipEntry outEntry = new ZipEntry(name);
                    if (entry.getTime() > 0) {
                        outEntry.setTime(entry.getTime());
                    }
                    zos.putNextEntry(outEntry);
                    try (InputStream is = zipFile.getInputStream(entry)) {
                        byte[] rawBytes = readAllBytes(is);
                        if (!entry.isDirectory() && name.endsWith(".dex")) {
                            hasDex = true;
                            byte[] rewritten = remapDexBytes(rawBytes);
                            zos.write(rewritten);
                        } else if (!entry.isDirectory()) {
                            zos.write(rawBytes);
                        }
                    }
                    zos.closeEntry();
                }
            }

            if (!hasDex) {
                tmpJar.delete();
                rawJar.setReadOnly();
                return rawJarPath;
            }

            if (remappedJar.exists()) {
                remappedJar.delete();
            }
            if (!tmpJar.renameTo(remappedJar)) {
                tmpJar.setReadOnly();
                return tmpJar.getAbsolutePath();
            }
            remappedJar.setReadOnly();
            return remappedJar.getAbsolutePath();
        } catch (Throwable th) {
            th.printStackTrace();
            rawJar.setReadOnly();
            return rawJarPath;
        }
    }

    private static byte[] remapDexBytes(byte[] dexBytes) throws IOException {
        DexBackedDexFile dexFile = DexBackedDexFile.fromInputStream(
                Opcodes.getDefault(),
                new BufferedInputStream(new ByteArrayInputStream(dexBytes))
        );
        DexRewriter rewriter = new DexRewriter(new RewriterModule() {
            @NonNull
            @Override
            public Rewriter<String> getTypeRewriter(@NonNull Rewriters rewriters) {
                return DexPackageRemapper::remapTypeDescriptor;
            }

            @NonNull
            @Override
            public Rewriter<Instruction> getInstructionRewriter(@NonNull Rewriters rewriters) {
                return new InstructionRewriter(rewriters) {
                    @NonNull
                    @Override
                    public Instruction rewrite(@NonNull Instruction instruction) {
                        if (instruction instanceof Instruction21c) {
                            Instruction21c inst = (Instruction21c) instruction;
                            if (inst.getReference() instanceof StringReference) {
                                String original = ((StringReference) inst.getReference()).getString();
                                String mapped = remapStringLiteral(original);
                                if (!mapped.equals(original)) {
                                    return new ImmutableInstruction21c(
                                            inst.getOpcode(),
                                            inst.getRegisterA(),
                                            new ImmutableStringReference(mapped)
                                    );
                                }
                            }
                        } else if (instruction instanceof Instruction31c) {
                            Instruction31c inst = (Instruction31c) instruction;
                            if (inst.getReference() instanceof StringReference) {
                                String original = ((StringReference) inst.getReference()).getString();
                                String mapped = remapStringLiteral(original);
                                if (!mapped.equals(original)) {
                                    return new ImmutableInstruction31c(
                                            inst.getOpcode(),
                                            inst.getRegisterA(),
                                            new ImmutableStringReference(mapped)
                                    );
                                }
                            }
                        }
                        return super.rewrite(instruction);
                    }
                };
            }

            @NonNull
            @Override
            public Rewriter<EncodedValue> getEncodedValueRewriter(@NonNull Rewriters rewriters) {
                return new EncodedValueRewriter(rewriters) {
                    @NonNull
                    @Override
                    public EncodedValue rewrite(@NonNull EncodedValue encodedValue) {
                        if (encodedValue instanceof StringEncodedValue) {
                            String original = ((StringEncodedValue) encodedValue).getValue();
                            String mapped = remapStringLiteral(original);
                            if (!mapped.equals(original)) {
                                return new ImmutableStringEncodedValue(mapped);
                            }
                        }
                        return super.rewrite(encodedValue);
                    }
                };
            }
        });

        DexFile rewrittenDex = rewriter.getDexFileRewriter().rewrite(dexFile);
        MemoryDataStore dataStore = new MemoryDataStore();
        DexPool.writeTo(dataStore, rewrittenDex);
        return Arrays.copyOf(dataStore.getBuffer(), dataStore.getSize());
    }

    private static String remapTypeDescriptor(String descriptor) {
        if (descriptor == null || descriptor.isEmpty()) {
            return descriptor;
        }
        int arrayDim = 0;
        int len = descriptor.length();
        while (arrayDim < len && descriptor.charAt(arrayDim) == '[') {
            arrayDim++;
        }
        String body = arrayDim > 0 ? descriptor.substring(arrayDim) : descriptor;
        String mappedBody;
        if (body.startsWith(OLD_QUICKJS_DESC)) {
            mappedBody = NEW_QUICKJS_DESC + body.substring(OLD_QUICKJS_DESC.length());
        } else {
            return descriptor;
        }
        return arrayDim > 0 ? descriptor.substring(0, arrayDim) + mappedBody : mappedBody;
    }

    private static String remapStringLiteral(String str) {
        if (str == null || str.isEmpty()) {
            return str;
        }
        String res = str;
        if (res.contains("com.whl.quickjs.") || res.contains("com/whl/quickjs/")) {
            res = res.replace("com.whl.quickjs.", "com.quick.tvbox.quickjs.")
                     .replace("com/whl/quickjs/", "com/quick/tvbox/quickjs/");
        }
        return res;
    }

    private static byte[] readAllBytes(InputStream is) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) != -1) {
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }
}
