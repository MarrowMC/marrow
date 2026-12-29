package com.marrow.mc264;

import com.marrow.hostcore.EntityExtrasCodec;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

/** Unit tests for {@link Mc264ItemDetails#componentPlain} fast path and {@link Mc264EntityExtras} (#3793). */
public final class Mc264EntityExtrasTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) throws Exception {
        // Bytecode check on compile-only CP: Tracker uses primitive Long2ObjectOpenHashMap and zero Long.valueOf.
        try (var in = Mc264EntityExtrasTest.class.getResourceAsStream("/com/marrow/mc264/Mc264EntityExtras$Tracker.class")) {
            check(in != null, "Tracker.class readable");
            var cf = java.lang.classfile.ClassFile.of().parse(in.readAllBytes());
            boolean usesLong2Obj = false;
            boolean usesLongValueOf = false;
            for (var m : cf.methods()) {
                var code = m.code().orElse(null);
                if (code == null) continue;
                for (var el : code) {
                    if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        if ("it/unimi/dsi/fastutil/longs/Long2ObjectOpenHashMap".equals(owner)) {
                            usesLong2Obj = true;
                        }
                        if ("java/lang/Long".equals(owner) && "valueOf".equals(name)) {
                            usesLongValueOf = true;
                        }
                    }
                }
            }
            check(usesLong2Obj, "Tracker uses Long2ObjectOpenHashMap");
            check(!usesLongValueOf, "Tracker does not call Long.valueOf");
        }

        check("".equals(Mc264ItemDetails.componentPlain(null, 64)), "null -> empty");

        if (Mc264EntityExtrasTest.class.getClassLoader().getResource("org/apache/commons/lang3/StringEscapeUtils.class") == null
            || Mc264EntityExtrasTest.class.getClassLoader().getResource("com/mojang/util/UndashedUuid.class") == null) {
            System.out.println("[Mc264EntityExtrasTest] SKIP Component parity checks on compile-only CP");
            System.out.println("[Mc264EntityExtrasTest] PASS (" + checks + " checks)");
            return;
        }

        int max = EntityExtrasCodec.MAX_CUSTOM_NAME_BYTES;
        String raw = "Guard 42";
        Component simple = Component.literal(raw);
        // Unstyled sibling-free literal within limit returns the exact underlying String with no copy.
        check(Mc264ItemDetails.componentPlain(simple, max) == raw, "simple literal returns underlying String");

        // Exact boundary (max + 1 chars) returns directly; max + 2 chars falls back and truncates identically.
        String exact = "a".repeat(max + 1);
        check(Mc264ItemDetails.componentPlain(Component.literal(exact), max) == exact, "exact max+1 literal");
        String over = "a".repeat(max) + "XYZ";
        Component overComp = Component.literal(over);
        check(Mc264ItemDetails.componentPlain(overComp, max).equals(overComp.getString(max + 1)),
            "oversized literal matches getString(max+1)");

        // 300-char 2-byte UTF-8 literal (600 UTF-8 bytes, <= max+1 chars).
        String utf8 = "\u00C5".repeat(300);
        Component utf8Comp = Component.literal(utf8);
        check(Mc264ItemDetails.componentPlain(utf8Comp, max).equals(utf8Comp.getString(max + 1)),
            "multibyte UTF-8 literal matches getString(max+1)");

        // Styled, sibling, and translatable components fall back to getString(max+1) cleanly.
        Component styled = Component.literal("Wolfie").withStyle(ChatFormatting.BOLD);
        check("Wolfie".equals(Mc264ItemDetails.componentPlain(styled, max)), "styled literal strips style");
        Component withSib = Component.literal("Alpha ").append(Component.literal("Beta"));
        check("Alpha Beta".equals(Mc264ItemDetails.componentPlain(withSib, max)), "sibling component flattened");
        Component tr = Component.translatable("entity.minecraft.armor_stand");
        check(Mc264ItemDetails.componentPlain(tr, max).equals(tr.getString(max + 1)), "translatable matches getString");

        // Empty literal and Integer.MAX_VALUE overflow guard.
        check("".equals(Mc264ItemDetails.componentPlain(Component.empty(), max)), "empty literal");
        check(raw.equals(Mc264ItemDetails.componentPlain(simple, Integer.MAX_VALUE)), "maxBytes=MAX_VALUE safe");

        System.out.println("[Mc264EntityExtrasTest] PASS (" + checks + " checks)");
    }
}