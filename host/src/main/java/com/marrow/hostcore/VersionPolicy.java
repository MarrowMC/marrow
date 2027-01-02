package com.marrow.hostcore;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Canonical versioning, {@code MMET} v1 {@code .clot} metadata, world {@code pack.lock.json}
 * downgrade protection, and {@code marrow:handshake} ({@code MHS1}) verification.
 *
 * <p>See {@code site/docs/specs/VERSIONING.md}.
 */
public final class VersionPolicy {
    /** Canonical Marrow SemVer string (mirrors {@code wire.MARROW_VERSION}). */
    public static final String MARROW_VERSION = "0.3.33";
    /** Expected {@code .bmod} vtable ABI version (mirrors {@code abi_vtable.ABI_VTABLE_VERSION}). */
    public static final int BMOD_ABI_VERSION = 4;
    /** Multiplayer handshake protocol version (mirrors {@code wire.NET_ABI_VERSION}). */
    public static final int NET_ABI_VERSION = 1;

    /** Little-endian FourCC {@code "MMET"} in {@code SECT_BIN_TABLES}. */
    public static final int FOURCC_MMET = 0x5445_4D4D;
    /** Little-endian FourCC {@code "MCAT"} for the rich mod-catalog subtable in {@code SECT_BIN_TABLES}. */
    public static final int FOURCC_MCAT = 0x5441_434D;
    /** Little-endian FourCC {@code "MCMD"} for the declarative Brigadier command-tree subtable in {@code SECT_BIN_TABLES}. */
    public static final int FOURCC_MCMD = 0x444D_434D;
    /** Little-endian FourCC {@code "BMOD"} in {@code SECT_BIN_TABLES}. */
    public static final int FOURCC_BMOD = 0x444F_4D42;
    /** Little-endian FourCC {@code "BWIN"} in {@code SECT_BIN_TABLES} (Windows {@code .bmod}). */
    public static final int FOURCC_BWIN = 0x4E49_5742;
    /** Little-endian FourCC {@code "BMAC"} in {@code SECT_BIN_TABLES} (macOS {@code .bmod}). */
    public static final int FOURCC_BMAC = 0x4341_4D42;
    /** Little-endian FourCC {@code "BLNX"} in {@code SECT_BIN_TABLES} (Linux {@code .bmod}). */
    public static final int FOURCC_BLNX = 0x584E_4C42;
    /**
     * Canonical SDK v3 service/opcode schema fingerprint (mirrors
     * {@code packages/sdk/opcodes_gen.blood} {@code SDK_SCHEMA_HASH}).
     */
    public static final long SDK_SCHEMA_HASH = 0x3F443D40B23D632CL;
    /**
     * Verified additive ABI v4 {@code SDK_SCHEMA_HASH} prefix snapshots (mirrors
     * {@code packages/sdk/opcodes_gen.blood} {@code is_compatible_sdk_schema_hash}).
     */
    private static final long[] COMPATIBLE_SDK_SCHEMA_HASHES = {
        0x3F443D40B23D632CL,
        0xA63AECBAA0AA30F5L,
        0xFAD9F24E036A4D1FL,
        0xB7B87DDD341AC2F6L,
        0xA9D317B917B14730L,
        0xBB471CFBDF794CACL,
        0xC0A1FC72FDBAD0CEL,
        0xD00194369BC0651AL,
        0x9B81E7C2A305F701L,
        0xFF2E53DBCE241E47L,
        0xACCC2E3913EBA3D7L,
        0x8F404B6796D99DF1L,
        0xE96ABDA453490C51L,
        0x894B92BEF2B6E400L,
        0xDD0286F063016FE4L,
        0x85913A0012CC2CEEL,
        0xB1AEAD6A51E4DD39L,
        0x23AE3B9D2D36D676L,
        0xAFD8D51C5F98D993L,
        0x2A630734F3F82BCEL,
        0x81956BED217C6117L,
        0x0E7C79905CECE7B2L,
        0x1DD1708343816B56L,
        0xC4063BDC756DCC64L,
        0xED1D8066E783B451L,
        0xF6F5B13EEA3B89F9L,
        0xDE48421F3F43DD4CL,
        0xDB42FF5644775A03L,
        0x1C219E32CB9908E0L,
        0x383B7A29DD9E44ACL,
        0x1E3F77ED7C8C628CL,
        0x1E4AAC4972966FD2L,
        0xDF7F229B016B7353L,
        0x62B8FF920C8D980EL,
        0x0A87EC3A6173F692L,
        0x674E4AA3222DAAADL,
        0x64B95931D268D06DL,
        0x5B3C5358EF1E3CD5L,
        0xE67F81E5CAD711B6L,
        0x53AE391A22ABF62FL,
        0x04654E99C8738E17L,
        0x3B1F7607FA65DEB8L,
        0x7D9B8EE7B4FF08E8L,
        0x29D2A9B094A9095AL,
        0xD1A3F096F716B70EL,
        0xDC5AE3885492529CL,
        0x25F0FB7D1F65539EL,
        0x3521C6CE09A65929L,
        0x518A3D684D6AA68DL,
        0xBCE9976A8AE5A7A5L,
        0xB30B428954BE358DL,
        0x0B4206F1E3126FBCL,
        0x0072823E71D8E4A8L,
        0x6798309F4779BCC6L,
        0xE2F38E08EA2B0371L,
        0x2A91CBF703D786CFL,
        0x257C2A6B4BE93581L,
        0x1B2E68A6BAF2BFA6L,
        0x33E9095F51F99C77L,
        0x7551E1B6B5292E81L,
        0x17F5D4E88696EF2AL,
        0xAE3D33F52FA318D6L,
        0xC6E239706E56CAA6L,
        0x55BA9B3FB16DBE3FL,
        0x58B842E4041D47BEL,
        0x41E4E07E69B0250EL,
        0x8EB14795D22B66C3L,
        0xC9F895CD7B700F75L,
        0x059343F7D0399F75L,
        0xD0E27AB3281AB8E5L,
        0x86FB760C42531458L,
        0x807AC29509D6CE51L,
        0xA7DB21794F972705L,
        0xF70AC727DC43BDFEL,
        0xC240BD0F0EF48447L,
        0x66C9BE346C0C6094L,
        0xABB163D8E8FAF462L,
        0x9B1011BFF5BCD325L,
        0x176CB0EA5EC39D07L,
        0xA0B791689A881BD8L,
        0x8FBDC643C7E61B63L,
        0x0EAEB71DCE29046CL,
        0xF052685AF45588DDL,
        0x779325E09FCBDEA5L,
        0xCEBD12B3F86B0585L,
        0xEE800262A95CC3B1L,
        0x1D33C816AB87966AL,
        0x3956E1EC11990569L,
        0x7A5507DAEA1DDD7BL,
        0x79D5D5FCEEF14AB8L,
        0x1DBD294A2048880AL,
        0x5FA8B1A02EFBF9FEL,
        0x7FF69294673460E1L,
        0x9EF6883C411F7AA9L,
        0x771F0E31655B4064L,
        0xA70901E609541C9CL,
        0xACE42671CE4B90DAL,
        0x2CFF57435A1813B0L,
        0x0164F6F32F2F9526L,
        0x186C74D50A2018E0L,
        0x76C6665591CEE95AL,
        0x76CF335D45BB4371L,
        0x86D210A1F18DBE6BL,
        0xBA55AFB61CCA5FCDL,
        0x740B43362ACB3C55L,
        0xA8D06AF1D7EA6EEEL,
        0x935964A53E0B2E2CL,
        0x2345ED5F07FB2704L,
        0x229B97292D22BB64L,
        0x4ABC036FC64ADD96L,
        0xF61E058D64D1BC52L,
        0x9438ECFFB45843EAL,
        0x16A245EF12ABA779L,
        0x01EC2899B83F20CEL,
        0x8240278DB7C7CA65L,
        0x07B9253D984A37D3L,
        0x8F90FCC8D09A817AL,
        0xC11D92B6AA746840L,
        0xCE4B9F19F3553A5BL,
        0xB212AE7CAC33BBC2L,
        0x50128EB359EA01FCL,
        0x795F3725400B175BL,
        0x8433B3134DAD5F74L,
        0xB7038E3111BB48B2L,
        0x7D75EE00C375C025L,
        0xD8C4734000376529L,
        0x0682198F9030688CL,
        0x919F37080AE2AB33L,
        0x9EE8C8891396F8CFL,
        0x3D5E992C3693B5FAL,
        0x72492913B1DB9588L,
        0x0B770DCA124FF036L,
        0x254A35C08898EF95L,
        0x4A5016CB97CBC52CL,
        0x01CB53B5B0244797L,
        0x1B66C04BB6684E84L,
        0xA44720AA6992656BL,
        0x6661D7CBA44F79EEL,
        0x954AD270CFC2294FL,
        0x886CEF425C663BE1L,
        0x748138D613A96CADL,
        0xF203B73E3963874CL,
        0x16896249FB56ABBFL,
        0x2D0C9E076CEFD1E3L,
        0x717EA70FCB7AE772L,
        0x60D7E6187DBA4288L,
        0x27BAB46B850BAB97L,
        0x65F9326597E28800L,
        0xA66DE2AAA79562FDL,
        0x9624B11E33DA189FL,
        0x5124F10C1FE61A83L,
        0x0D1E06016D64B702L,
        0x6E287266C9F0D150L,
        0x9B65D8FDF0F82D22L,
        0x3CDE8619156246E2L,
        0xDA1ECEFD90CE3E3EL,
        0xA0FC447F1CF87763L,
        0x2FFF68B1ACBA03E8L,
        0xB93D0C65C5A6C529L,
        0x6011C5D02892C0C6L,
        0xB485F4D439EA3728L,
        0x38F00237A332BF6BL,
        0xB750E98C56117EB2L,
        0xC8299E47D551518BL,
        0x0BE6C37C9E309728L,
        0xEF23A5078B0B3DA7L,
        0x255A8A4D7F8487FFL,
        0x362E1F003C880D6DL,
        0xD0961EB43BB7ED70L,
        0x2387FFBA1CC0BC61L,
        0x81825B8103D2FED4L,
        0xECEE3B0A4F5E264DL,
        0x40A75CEFB8538F4DL,
        0xCE265E7C5BF7A143L,
        0xD74F964DF7FEDE9BL,
        0xF254AF8C6BA5AECEL,
        0xD94F67DA81939FD8L,
        0x30190C3869454937L,
        0xF2F494B366200C16L,
        0xAD2EDC3855A293E6L,
        0xED12912531D6278FL,
        0xD6D0F8B2ECD4858DL,
        0x5A36511E6792C6F0L,
        0xFD71EBFA0BFAAA51L,
        0xC1615B9F2A519B8AL,
        0xB55A901BF1F67AC3L,
        0x435AE81FA15B82BFL,
        0xCE876F475775D220L,
        0x25E7015ECA08CE04L,
        0x5341F88D34A36249L,
        0x132F6466B73E7A5EL,
        0x552B3AAE462F4064L,
        0x2707C4C0571BC7D2L,
        0xF649E70E60CBC358L,
        0x071AE8DB6DF557D8L,
        0xB13FE775ED372B54L,
        0x8AA1F3061AF43C2CL,
        0xF2BA9DEC01477B7BL,
        0xB8559D8A86EC4802L,
        0xC9470014B2632199L,
        0x206780A5CC32237AL,
        0x9D1CAF8414B79125L,
        0x91EF5BCA501BE19BL,
        0xAC1022912082B98EL,
        0x23334274D0AD7CFFL,
        0x00184685AC4062A1L,
        0x895FF8E01328F567L,
        0x497E6C4F0BA8B9DAL,
        0x75F15C6989243113L,
        0x137700760A324FE8L,
        0x3F1B2FBB21987AB8L,
        0x7E8466A721C75DD0L,
        0x56CCED81A3F21484L,
        0x1380CC03E4A71BCBL,
        0xD25C8545F9EE1325L,
        0xC9B7CC2C97AAD4D2L,
        0xD1F4C74A9BB8CED6L,
        0xB40A3E488E8ED19BL,
        0x089652853A71F6A3L,
        0x6BB6A094930D1EDFL,
        0x34EDDD9F410BD980L,
        0x2BFEB1B66A5DF993L,
        0x7AEF8A02594FF659L,
        0xBF0BDD19353BD848L,
        0x97A5A8540E053BF1L,
        0xCC2E775E4A14E8CFL,
        0xB59FBF25A13C0402L,
        0x689C6CF533FC9F1EL,
        0x9EA3133694F29239L,
        0x1E200CBC7DDD7F47L,
        0x400F7700150C623DL,
        0x65B78897CF717487L,
        0xDB7D9784D657825AL,
        0xEC7CF56B61E84BB6L,
        0x3C400BD4764160F8L,
        0xFE9B174F80E7DD57L,
        0x2B7B0B6020651815L,
        0x0B1596A81E03676DL,
        0x4F0E8EE967DD3D49L,
        0xD12A34EF2D35C529L,
        0x7DF47DB2147D6F30L,
        0xFF541E69427F3C2BL,
        0x41DEF395EA9B8187L,
        0x5D601DD6A93885C5L,
        0xDD6D5E1D1AB5A9AEL,
        0x563423271C202C9DL,
        0x093DECEB37881804L,
        0x88E4C3761C268E18L,
        0x8A009F490CAE75BEL,
        0x2A818E0A460684B2L,
        0xA8B183E58C8B046DL,
        0x7F4F8C1AB3A125D2L,
        0x11BB1CE3A692712FL,
        0xD5FC3FAF89FDA6D0L,
        0xC78A502C4AE440E1L,
        0x566ABCED15BA563AL,
        0xC887837B601BD2BCL,
        0xBDA0AFE0361888DFL,
        0x74D64DDBA19B83FCL,
        0x64D297B3E55FF7FCL,
        0xDDF1325993212855L,
        0x99D5B667DD24CF4AL,
        0xAE9F998E93634360L,
        0xC11DD59C5CF55AD0L,
        0x4D901B3A5CC7919DL,
        0x9D10D7F43F431ED2L,
        0x5961592EE06F8A13L,
        0x44A96D16D03E532BL,
        0x5ACB902A8C299A99L,
        0xC881BFB81E650B1EL,
        0x5A5C144F78B1B70AL,
        0x97E7035BE7E0B5EAL,
        0x8BB7922192F9E2EEL,
        0x3B62A8BF774D92BAL,
        0x1F60D4B172F72EEEL,
        0x672B3086B650BF7EL,
        0x38029D24082437AAL,
        0x3A8F23A34A1AF429L,
        0xE697C55B60AFE20AL,
        0x02D515E260EC9DB3L,
        0xAFA0AF54B0A3FEB9L,
        0x6C7BB546975F9E1AL,
        0x4318E46E5D79D369L,
        0x2713BB0C21AC53BAL,
        0xAA4D8A43C45D537BL,
        0x0073FC91A9F06DA3L,
        0x47C895948F105D80L,
        0xC49AAAA7E45C1A9EL,
        0x618CBFCAB7FF5013L,
        0xAB1CF759741AB108L,
        0x1E714BF64720FB9EL,
        0xACCAB7379BCAAB85L,
        0x7AF41FACFACFFAD4L,
        0xAA5B8362BF05B0E1L,
        0xC80CAABCD0E4DA03L,
        0xE66624EAB263E943L,
        0xCF022E7E8374E09AL,
        0x861DD81587EEE901L,
        0x14EDE9F0A71C9F16L,
        0x951DB858ADF1B546L,
        0x7AFAFDFFFF39A1FDL,
        0xEBFE82A142B3FF4CL,
        0x1C8FAB5AED061392L,
        0xCFFF218DBBE7C501L,
        0xD301425A3C69F1C9L,
        0xCCBA28E86B3B65B3L,
        0x4300B5E946B6B30FL,
        0x8C08984EE81225F9L,
        0x726AA560EC18A9F7L,
        0xA7F67FB6E97AB12FL,
        0x03BA03F618F7E186L,
        0x945960E9E3034B77L,
        0xFD34F9D848D2AAF2L,
        0x8B370C11F1674C4FL,
        0x7BBBC8D014E2BD70L,
        0x3F236FC273164EA9L,
        0x1979CAB093B1DAB5L,
        0x25DD4A851D5E62EAL,
        0x4521FA8592AC7F21L,
        0xD3C57E9CAAD9DFEFL,
        0x6F871F9857E340B6L,
        0x001D17BC454B0E6DL,
        0xFFA118DA3588B534L,
        0x1BF4995AFEA99998L,
        0x2CEA475E2679A569L,
        0x5DA1D58D981A7FFFL,
        0x0E4611153AE9B44AL,
        0x32DE21984CBE9946L,
        0x6F7FB62602418EE1L,
        0x1AECB5AA9DDB141EL,
        0xEFD215AE648041DDL,
        0x5A1A4FFEB926E0A9L,
        0xB19BF5A8C4EF8AD2L,
        0x52C8314B438B2AF2L,
        0xB6792BFDF22E2FB9L,
        0x75E47FD5CE045EB3L,
        0x64A2ADAA27C2D0CBL,
        0xB6001830617CADF7L,
        0xFE9275D4853AB411L,
        0x820F30BED43AFD52L,
        0x52CC7F83AC81651FL,
        0xC37478B59559681AL,
        0xCF8F72F250ADBAA8L,
        0x0B4908A82CFC5FD9L,
        0x6406B20C1156427DL,
        0x816B15EEC8321C3EL,
        0x112A6D7A8D4407A0L,
        0x7238320CC1B8F9C1L,
        0xC445AA1F434E8AB4L,
        0xE61D73AF460AEFEBL,
        0x0FDF12AB58B9DC26L,
        0xE0D7479F2DB8CE50L,
        0xF5C8AC2DDE86D312L,
        0x6432E9F2D409D2E1L,
        0x0CA54F6274EEBDEFL,
        0xB0BBB4D32A4CDE3AL,
        0x84B13AFB4911845FL,
        0x2995F92DEA182809L,
        0xBED1F86FF0461F28L,
        0x25691876300EC79DL,
        0xA8CDE4E180470A45L,
        0x5B10CFC87C3EC92AL,
        0xE9B187D02C71154AL,
        0x617843B987948C5AL,
        0x114D896AC5F8569CL,
        0xBFABA0E1EF51CD97L,
        0x42900D432C123407L,
        0x5FFF3E4893EE68DAL,
        0x657578531C4C576AL,
        0x3D717BA9B4839787L,
        0x4E4334C41CCFC5A3L,
        0x6FD2F79DE4293254L,
        0x6E2B532A79972E5EL,
        0x04393F27529464E3L,
        0x6B2EB085AE82C46CL,
        0x0169688CC992D764L,
        0xA948C1F3E0C4EE92L,
        0xE9C0C37F0C3634E2L,
        0xF8D420A21541E146L,
        0x67E8573C303F5493L,
        0x50A7C72DFA9E73EAL,
        0xA4A286F2EE2BEE32L,
        0x33065381A59280E0L,
        0xA6D59BC456BDCE2CL,
        0x401F8E54D26B0023L,
        0xF500312FC3B2E8B3L,
        0x73FD4470146AB7CDL,
        0x664D7325EBF454C9L,
        0xFC0840D14B39C34DL,
        0xF774DC41F9F40B9DL,
        0x0779CE308668042AL,
        0xF76265F7C7C80850L,
        0x68FAC8E77D66F1F1L,
        0x6C6BDB50FDEA1EA3L,
        0x57A83DF823EDF11FL,
        0x445ABFAD2B0A9CFAL,
        0x0E35FF827C5260FDL,
        0xD4CB3CDF305D6FB0L,
        0xB0DCC11B2FC9317AL,
        0xADA51886094E9D5DL,
    };
    public static final int MMET_FORMAT_VERSION = 1;
    public static final int MMET_HEADER_BYTES = 48;
    public static final int MMET_MAX_VER_BYTES = 64;

    /** Canonical multiplayer handshake channel and {@code "MHS1"} 24-byte frame. */
    public static final String HANDSHAKE_CHANNEL = "marrow:handshake";
    public static final int HANDSHAKE_MAGIC = 0x3153_484D;
    public static final int HANDSHAKE_BYTES = 24;

    /** Default server ticks (10 s at 20 TPS) to wait for a client {@code MHS1} reply when mods are required. */
    public static final int HANDSHAKE_TIMEOUT_TICKS = 200;
    /** Minimum allowed {@code MHS1} reply timeout in server ticks (1 s at 20 TPS). */
    public static final int MIN_HANDSHAKE_TIMEOUT_TICKS = 20;
    /** System property overriding {@link #HANDSHAKE_TIMEOUT_TICKS} (clamped to {@code >= 20}). */
    public static final String PROP_HANDSHAKE_TIMEOUT_TICKS = "marrow.handshakeTimeoutTicks";

    /** System property allowing an explicit world downgrade for manual recovery. */
    public static final String PROP_ALLOW_WORLD_DOWNGRADE = "marrow.allowWorldDowngrade";

    private static final Pattern P_MC_CODE = Pattern.compile("\"mc_code\"\\s*:\\s*(\\d+)");
    private static final Pattern P_DATA_VER = Pattern.compile("\"world_data_version\"\\s*:\\s*(\\d+)");
    private static final Pattern P_REQ_HASH = Pattern.compile("\"required_pack_hash\"\\s*:\\s*\"0x([0-9a-fA-F]{1,16})\"");

    private VersionPolicy() {}

    /** Decoded {@code MMET} v1 subtable from a {@code .clot} image. */
    public record ClotMeta(
        int mcCode,
        int bmodAbiVersion,
        int sdkVersion,
        int netAbiVersion,
        long sdkSchemaHash,
        long requiredPackHash,
        int worldDataVersion,
        String marrowVersion
    ) {}

    /** Structured compatibility check outcome. {@code code == null} means accepted. */
    public record Verdict(String code, String message) {
        public static final Verdict OK = new Verdict(null, "");
        public boolean ok() { return code == null; }
    }

    /** Decoded {@code MHS1} 24-byte multiplayer handshake frame. */
    public record Handshake(int netAbi, int mcCode, int bmodAbi, long requiredPackHash) {}

    /** Returns the known Minecraft {@code DataVersion} for {@code mcCode}, or {@code 0}. */
    public static int dataVersionForMc(int mcCode) {
        return switch (mcCode) {
            case HostAbi.MC_26_4_1 -> 5141;
            case HostAbi.MC_26_1_2 -> 4790;
            case HostAbi.MC_1_21_1 -> 3955;
            default -> 0;
        };
    }

    /** Formats a packed Minecraft version code (for example {@code 260401 -> "26.4.1"}). */
    public static String formatMc(int mcCode) {
        int major = mcCode / 10000;
        int minor = (mcCode / 100) % 100;
        int patch = mcCode % 100;
        return patch == 0 ? (major + "." + minor) : (major + "." + minor + "." + patch);
    }

    /** Formats an unsigned 64-bit hash as {@code 0x} + 16 lowercase hex digits. */
    public static String hex64(long v) {
        return String.format("0x%016x", v);
    }

    /** Decodes an {@code MMET} v1 byte slice, or returns {@code null} if malformed/unsupported. */
    public static ClotMeta decodeMmet(byte[] raw) {
        if (raw == null || raw.length < MMET_HEADER_BYTES) {
            return null;
        }
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        if (bb.getInt(0) != FOURCC_MMET || bb.getInt(4) != MMET_FORMAT_VERSION) {
            return null;
        }
        int mcCode = bb.getInt(8);
        int bmodAbi = bb.getInt(12);
        int sdkVer = bb.getInt(16);
        int netAbi = bb.getInt(20);
        long schemaHash = bb.getLong(24);
        long reqHash = bb.getLong(32);
        int dataVer = bb.getInt(40);
        int verLen = bb.getInt(44);
        if (verLen < 0 || verLen > MMET_MAX_VER_BYTES || MMET_HEADER_BYTES + verLen > raw.length) {
            return null;
        }
        String ver = verLen == 0 ? "" : new String(raw, MMET_HEADER_BYTES, verLen, StandardCharsets.UTF_8);
        return new ClotMeta(mcCode, bmodAbi, sdkVer, netAbi, schemaHash, reqHash, dataVer, ver);
    }

    /** Returns {@code true} when {@code fourcc} is any embedded {@code .bmod} subtable tag ({@code BMOD}/{@code BWIN}/{@code BMAC}/{@code BLNX}). */
    public static boolean isBmodFourcc(int fourcc) {
        return fourcc == FOURCC_BMOD
            || fourcc == FOURCC_BWIN
            || fourcc == FOURCC_BMAC
            || fourcc == FOURCC_BLNX;
    }

    /**
     * Returns {@code true} when {@code hash} equals {@link #SDK_SCHEMA_HASH} or a verified
     * additive ABI v4 prefix snapshot from {@code packages/sdk/opcodes_gen.blood}.
     */
    public static boolean isCompatibleSdkSchemaHash(long hash) {
        if (hash == 0L) {
            return false;
        }
        for (long allowed : COMPATIBLE_SDK_SCHEMA_HASHES) {
            if (allowed == hash) {
                return true;
            }
        }
        return false;
    }

    /** Returns a copy of the compatible ABI v4 {@code SDK_SCHEMA_HASH} table for parity tests. */
    static long[] compatibleSdkSchemaHashes() {
        return COMPATIBLE_SDK_SCHEMA_HASHES.clone();
    }

    /**
     * Validates a {@code .clot}'s {@code MMET} record against the running host, failing closed on
     * missing or malformed metadata, mismatched Minecraft version, and (when {@code hasBmod} is
     * {@code true}) mismatched {@code .bmod} ABI version or incompatible {@code sdkSchemaHash}.
     */
    public static Verdict checkClotCompat(String fileName, ClotMeta meta, int hostMcCode, boolean hasBmod) {
        if (meta == null) {
            String hint = hostMcCode != 0
                ? "Re-fuse with 'marrow fuse --mc " + formatMc(hostMcCode) + "'."
                : "Re-fuse with 'marrow fuse'.";
            return new Verdict(
                "CLOT_MMET_MISSING",
                "Refused " + fileName + ": pack is missing valid MMET metadata. " + hint
            );
        }
        if (hostMcCode != 0 && meta.mcCode() != hostMcCode) {
            String packMc = meta.mcCode() != 0 ? formatMc(meta.mcCode()) : "unknown";
            String hostMc = formatMc(hostMcCode);
            return new Verdict(
                "CLOT_MC_MISMATCH",
                "Refused " + fileName + ": pack was fused for Minecraft " + packMc
                    + ", but this instance runs Minecraft " + hostMc
                    + ". Re-fuse with 'marrow fuse --mc " + hostMc + "' or launch a " + packMc + " instance."
            );
        }
        if (hasBmod) {
            String pver = (meta.marrowVersion() == null || meta.marrowVersion().isEmpty())
                ? "unknown"
                : meta.marrowVersion();
            if (meta.bmodAbiVersion() != BMOD_ABI_VERSION) {
                return new Verdict(
                    "CLOT_ABI_MISMATCH",
                    "Refused " + fileName + ": pack uses Marrow .bmod ABI v" + meta.bmodAbiVersion()
                        + " (Marrow " + pver + "), but this host expects ABI v" + BMOD_ABI_VERSION
                        + " (Marrow " + MARROW_VERSION + "). Rebuild the pack or switch to Marrow " + pver + "."
                );
            }
            if (!isCompatibleSdkSchemaHash(meta.sdkSchemaHash())) {
                return new Verdict(
                    "CLOT_SDK_MISMATCH",
                    "Refused " + fileName + ": pack SDK schema hash " + hex64(meta.sdkSchemaHash())
                        + " (Marrow " + pver + ") is incompatible with host SDK schema "
                        + hex64(SDK_SCHEMA_HASH) + " (Marrow " + MARROW_VERSION
                        + "). Rebuild the pack against a compatible Marrow SDK."
                );
            }
        }
        return Verdict.OK;
    }

    private static final int MAX_WORLD_LOCK_COMPARE_BYTES = 1024 * 1024;
    private static final int WORLD_LOCK_COMPARE_BUF_BYTES = 4096;

    /**
     * Atomically writes {@code <worldDir>/.marrow/pack.lock.json}, skipping the temp-file write
     * and replacement when an existing non-symlink regular file is already byte-identical.
     */
    public static void writeWorldLock(Path worldDir, int mcCode, long requiredPackHash, List<Path> clots) throws IOException {
        if (worldDir == null) {
            return;
        }
        Path metaDir = worldDir.resolve(".marrow");
        Path target = metaDir.resolve("pack.lock.json");
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\n");
        sb.append("  \"schema\": 1,\n");
        sb.append("  \"mc\": \"").append(formatMc(mcCode)).append("\",\n");
        sb.append("  \"mc_code\": ").append(mcCode).append(",\n");
        sb.append("  \"world_data_version\": ").append(dataVersionForMc(mcCode)).append(",\n");
        sb.append("  \"marrow_version\": \"").append(MARROW_VERSION).append("\",\n");
        sb.append("  \"host_abi\": ").append(HostAbi.ABI_VERSION).append(",\n");
        sb.append("  \"bmod_abi\": ").append(BMOD_ABI_VERSION).append(",\n");
        sb.append("  \"required_pack_hash\": \"").append(hex64(requiredPackHash)).append("\",\n");
        sb.append("  \"clots\": [");
        if (clots != null) {
            for (int i = 0; i < clots.size(); i++) {
                if (i > 0) sb.append(", ");
                Path fn = clots.get(i).getFileName();
                String name = (fn != null ? fn.toString() : clots.get(i).toString())
                    .replace("\\", "\\\\").replace("\"", "\\\"");
                sb.append('"').append(name).append('"');
            }
        }
        sb.append("]\n}\n");
        byte[] expected = sb.toString().getBytes(StandardCharsets.UTF_8);
        if (matchesExistingRegularFile(target, expected)) {
            return;
        }
        Files.createDirectories(metaDir);
        Path tmp = metaDir.resolve("pack.lock.json.tmp");
        Files.write(tmp, expected);
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * Returns {@code true} only when {@code target} is an existing non-symlink regular file whose
     * exact bytes equal {@code expected}, reading at most {@code expected.length + 1} bytes through
     * a single channel handle. Any error, mismatch, or concurrent growth returns {@code false}.
     */
    static boolean matchesExistingRegularFile(Path target, byte[] expected) {
        if (target == null || expected == null || expected.length > MAX_WORLD_LOCK_COMPARE_BYTES) {
            return false;
        }
        try {
            if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                return false;
            }
            try (SeekableByteChannel ch = Files.newByteChannel(
                    target, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                if (ch.size() != expected.length) {
                    return false;
                }
                int bufCap = Math.min(expected.length + 1, WORLD_LOCK_COMPARE_BUF_BYTES);
                byte[] chunk = new byte[bufCap];
                ByteBuffer buf = ByteBuffer.wrap(chunk);
                int pos = 0;
                for (;;) {
                    buf.clear();
                    int n = ch.read(buf);
                    if (n < 0) {
                        return pos == expected.length;
                    }
                    if (n == 0 || pos + n > expected.length) {
                        return false;
                    }
                    if (!Arrays.equals(chunk, 0, n, expected, pos, pos + n)) {
                        return false;
                    }
                    pos += n;
                }
            }
        } catch (IOException | UnsupportedOperationException e) {
            return false;
        }
    }

    /**
     * Checks {@code <worldDir>/.marrow/pack.lock.json} on world load.
     *
     * <p>Returns {@code WORLD_DOWNGRADE_REFUSED} (fatal unless overridden),
     * {@code WORLD_UPGRADE_DETECTED} (warning), {@code WORLD_PACK_CHANGED} (warning), or {@link Verdict#OK}.
     */
    public static Verdict checkWorldLock(Path worldDir, int curMcCode, long curRequiredPackHash, HostDiagRing diag) {
        if (worldDir == null) {
            return Verdict.OK;
        }
        Path lock = worldDir.resolve(".marrow").resolve("pack.lock.json");
        if (!Files.isRegularFile(lock)) {
            return Verdict.OK;
        }
        final String raw;
        try {
            raw = Files.readString(lock, StandardCharsets.UTF_8);
        } catch (IOException e) {
            if (diag != null) {
                diag.warn("WORLD_LOCK_READ_FAIL", "Could not read " + lock + ": " + e.getMessage());
            }
            return Verdict.OK;
        }
        int savedMc = parseIntField(P_MC_CODE, raw);
        int savedDv = parseIntField(P_DATA_VER, raw);
        long savedHash = parseHex64Field(P_REQ_HASH, raw);
        int curDv = dataVersionForMc(curMcCode);
        String worldName = worldDir.getFileName() != null ? worldDir.getFileName().toString() : worldDir.toString();

        boolean mcDown = savedMc > 0 && curMcCode > 0 && savedMc > curMcCode;
        boolean dvDown = savedDv > 0 && curDv > 0 && savedDv > curDv;
        if (mcDown || dvDown) {
            String msg = "Refused to open world '" + worldName + "': saved on Minecraft " + formatMc(savedMc)
                + " (DataVersion " + savedDv + "), cannot downgrade to " + formatMc(curMcCode)
                + " (DataVersion " + curDv + "). Open it with a " + formatMc(savedMc)
                + " instance (or pass -D" + PROP_ALLOW_WORLD_DOWNGRADE + "=true after backing up).";
            return new Verdict("WORLD_DOWNGRADE_REFUSED", msg);
        }
        boolean mcUp = savedMc > 0 && curMcCode > 0 && savedMc < curMcCode;
        boolean dvUp = savedDv > 0 && curDv > 0 && savedDv < curDv;
        if ((mcUp || dvUp) && diag != null) {
            diag.warn(
                "WORLD_UPGRADE_DETECTED",
                "World '" + worldName + "' was saved on Minecraft " + formatMc(savedMc)
                    + " (DataVersion " + savedDv + ") and is opening on " + formatMc(curMcCode)
                    + " (DataVersion " + curDv + "). Keep a backup before saving."
            );
        }
        if (savedHash != 0L && curRequiredPackHash != 0L && savedHash != curRequiredPackHash && diag != null) {
            diag.warn(
                "WORLD_PACK_CHANGED",
                "World '" + worldName + "' required modpack hash changed from "
                    + hex64(savedHash) + " to " + hex64(curRequiredPackHash) + "."
            );
        }
        return Verdict.OK;
    }

    /** Encodes a 24-byte little-endian {@code MHS1} handshake frame. */
    public static byte[] encodeHandshake(int mcCode, long requiredPackHash) {
        byte[] out = new byte[HANDSHAKE_BYTES];
        ByteBuffer bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, HANDSHAKE_MAGIC);
        bb.putInt(4, NET_ABI_VERSION);
        bb.putInt(8, mcCode);
        bb.putInt(12, BMOD_ABI_VERSION);
        bb.putLong(16, requiredPackHash);
        return out;
    }

    /** Decodes a 24-byte {@code MHS1} handshake frame, or returns {@code null} if malformed. */
    public static Handshake decodeHandshake(byte[] raw) {
        if (raw == null || raw.length != HANDSHAKE_BYTES) {
            return null;
        }
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        if (bb.getInt(0) != HANDSHAKE_MAGIC) {
            return null;
        }
        return new Handshake(bb.getInt(4), bb.getInt(8), bb.getInt(12), bb.getLong(16));
    }

    /**
     * Verifies a client's {@code MHS1} handshake against the server's required tuple.
     *
     * <p>When {@code serverRequiredPackHash == 0}, the server has no {@code .Both} content mods,
     * so any client on the matching Minecraft version and network ABI is accepted.
     */
    public static Verdict verifyHandshake(int serverMcCode, long serverRequiredPackHash, Handshake client) {
        return verifyHandshake(NET_ABI_VERSION, serverMcCode, serverRequiredPackHash, client);
    }

    /** Verifies a client {@code MHS1} handshake against an explicit server protocol, MC version, and pack hash. */
    public static Verdict verifyHandshake(int serverNetAbi, int serverMcCode, long serverRequiredPackHash, Handshake client) {
        if (client == null) {
            return new Verdict("NET_HANDSHAKE_ABI", "Invalid Marrow handshake packet. Update Marrow to match the server.");
        }
        if (client.mcCode() != serverMcCode) {
            return new Verdict(
                "NET_HANDSHAKE_MC",
                "Incompatible Minecraft version: server is " + formatMc(serverMcCode)
                    + ", client is " + formatMc(client.mcCode()) + "."
            );
        }
        if (client.netAbi() != serverNetAbi) {
            return new Verdict(
                "NET_HANDSHAKE_ABI",
                "Incompatible Marrow network protocol: server is v" + serverNetAbi
                    + ", client is v" + client.netAbi() + ". Update Marrow to match the server."
            );
        }
        if (serverRequiredPackHash != 0L && client.requiredPackHash() != serverRequiredPackHash) {
            return new Verdict(
                "NET_HANDSHAKE_PACK",
                "Incompatible modpack: server requires pack " + hex64(serverRequiredPackHash)
                    + ", client has " + hex64(client.requiredPackHash())
                    + ". Client-only mods are ignored; sync your instance to the server's modpack."
            );
        }
        return Verdict.OK;
    }

    /** Returns the configured {@code MHS1} reply timeout in server ticks (clamped to {@code >= 20}). */
    public static int handshakeTimeoutTicks() {
        int raw = Integer.getInteger(PROP_HANDSHAKE_TIMEOUT_TICKS, HANDSHAKE_TIMEOUT_TICKS);
        return Math.max(MIN_HANDSHAKE_TIMEOUT_TICKS, raw);
    }

    /** Returns {@code true} once {@code nowTick} has reached or passed {@code deadlineTick}. */
    public static boolean isHandshakeExpired(long nowTick, long deadlineTick) {
        return nowTick >= deadlineTick;
    }

    /** Builds the {@code NET_HANDSHAKE_TIMEOUT} disconnect verdict for clients that never reply to {@code MHS1}. */
    public static Verdict handshakeTimeoutVerdict(int serverMcCode, long serverRequiredPackHash) {
        return new Verdict(
            "NET_HANDSHAKE_TIMEOUT",
            "This server requires Marrow " + MARROW_VERSION
                + " (Minecraft " + formatMc(serverMcCode) + ") and modpack "
                + hex64(serverRequiredPackHash)
                + ". Install Marrow from https://marrowmc.com to join."
        );
    }

    private static int parseIntField(Pattern p, String raw) {
        Matcher m = p.matcher(raw);
        if (!m.find()) return 0;
        try {
            return Integer.parseInt(m.group(1));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static long parseHex64Field(Pattern p, String raw) {
        Matcher m = p.matcher(raw);
        if (!m.find()) return 0L;
        try {
            return Long.parseUnsignedLong(m.group(1), 16);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}