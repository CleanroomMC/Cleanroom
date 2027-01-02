/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.bedrock;

import java.lang.classfile.ClassFile;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.IntConsumer;

import static com.cleanroommc.cleanroom.boot.util.RawClassReader.TAG_CLASS;
import static com.cleanroommc.cleanroom.boot.util.RawClassReader.TAG_DOUBLE;
import static com.cleanroommc.cleanroom.boot.util.RawClassReader.TAG_DYNAMIC;
import static com.cleanroommc.cleanroom.boot.util.RawClassReader.TAG_FIELDREF;
import static com.cleanroommc.cleanroom.boot.util.RawClassReader.TAG_FLOAT;
import static com.cleanroommc.cleanroom.boot.util.RawClassReader.TAG_INTEGER;
import static com.cleanroommc.cleanroom.boot.util.RawClassReader.TAG_INTERFACE_METHODREF;
import static com.cleanroommc.cleanroom.boot.util.RawClassReader.TAG_INVOKE_DYNAMIC;
import static com.cleanroommc.cleanroom.boot.util.RawClassReader.TAG_LONG;
import static com.cleanroommc.cleanroom.boot.util.RawClassReader.TAG_METHODREF;
import static com.cleanroommc.cleanroom.boot.util.RawClassReader.TAG_METHOD_HANDLE;
import static com.cleanroommc.cleanroom.boot.util.RawClassReader.TAG_METHOD_TYPE;
import static com.cleanroommc.cleanroom.boot.util.RawClassReader.TAG_MODULE;
import static com.cleanroommc.cleanroom.boot.util.RawClassReader.TAG_NAME_AND_TYPE;
import static com.cleanroommc.cleanroom.boot.util.RawClassReader.TAG_PACKAGE;
import static com.cleanroommc.cleanroom.boot.util.RawClassReader.TAG_STRING;
import static com.cleanroommc.cleanroom.boot.util.RawClassReader.TAG_UTF8;

/**
 * Reads a class file in place (JVMS 4) without building a model of it. It accepts and rejects what the JDK's ClassFile
 * API does when asked for the same parts, so it checks each constant and attribute only once something reads it.
 * <p>
 * One instance reads many classes through its reusable {@link #data}. A malformed class throws
 * {@link IllegalArgumentException}.
 */
final class ClassBytesScanner {

    static final int SIGNATURE = 0;
    static final int SOURCE_FILE = 1;
    static final int ENCLOSING_METHOD = 2;
    static final int INNER_CLASSES = 3;
    static final int NEST_HOST = 4;
    static final int NEST_MEMBERS = 5;
    static final int PERMITTED_SUBCLASSES = 6;
    static final int RECORD = 7;
    static final int VISIBLE_ANNOTATIONS = 8;
    static final int INVISIBLE_ANNOTATIONS = 9;
    static final int VISIBLE_TYPE_ANNOTATIONS = 10;
    static final int INVISIBLE_TYPE_ANNOTATIONS = 11;
    static final int VISIBLE_PARAMETER_ANNOTATIONS = 12;
    static final int INVISIBLE_PARAMETER_ANNOTATIONS = 13;
    static final int ANNOTATION_DEFAULT = 14;
    static final int CONSTANT_VALUE = 15;
    static final int EXCEPTIONS = 16;
    static final int CODE = 17;
    static final int METHOD_PARAMETERS = 18;
    static final int DEPRECATED = 19;
    private static final int LOCAL_VARIABLE_TABLE = 20;
    private static final int LOCAL_VARIABLE_TYPE_TABLE = 21;
    static final int ATTRIBUTES = 22;
    /**
     * What {@link #attributes} reads the attributes of
     */
    static final int CLASS_OR_MEMBER = 0;
    static final int METHOD = 1;
    static final int CODE_ATTRIBUTE = 2;

    private static final String[] NAMES = {
            "Signature", "SourceFile", "EnclosingMethod", "InnerClasses", "NestHost", "NestMembers",
            "PermittedSubclasses", "Record", "RuntimeVisibleAnnotations", "RuntimeInvisibleAnnotations",
            "RuntimeVisibleTypeAnnotations", "RuntimeInvisibleTypeAnnotations", "RuntimeVisibleParameterAnnotations",
            "RuntimeInvisibleParameterAnnotations", "AnnotationDefault", "ConstantValue", "Exceptions", "Code",
            "MethodParameters", "Deprecated", "LocalVariableTable", "LocalVariableTypeTable"
    };
    private static final byte[][] NAME_BYTES = Arrays.stream(NAMES)
            .map(name -> name.getBytes(StandardCharsets.US_ASCII))
            .toArray(byte[][]::new);
    private static final int LATEST_MAJOR = ClassFile.latestMajorVersion();

    private byte[] buffer = new byte[1 << 14];
    /**
     * The class, or a larger buffer that starts with it
     */
    byte[] data = buffer;
    int length;
    /**
     * Where the sequential reads of annotations continue
     */
    int at;

    /**
     * Each constant's offset in {@link #data}, 0 for the unusable slot after a long or double
     */
    private int[] constants = new int[512];
    private int count;
    private int header;
    /**
     * The fields' offsets, then the methods'
     */
    private int[] members = new int[64];
    private int fields;
    private int methods;
    private int attributes;

    /**
     * Takes a class from {@code bytes}, which the scanner reads but never writes.
     */
    void load(byte[] bytes) {
        data = bytes;
        length = bytes.length;
    }

    /**
     * @return the reusable buffer for the next class, of {@code size} bytes or more
     */
    byte[] buffer(int size) {
        if (size > buffer.length) {
            buffer = new byte[Math.max(buffer.length * 2, size)];
        }
        data = buffer;
        length = size;
        return buffer;
    }

    /**
     * Walks the constant pool and skips over the fields and methods.
     *
     * @param needles each looked for among the pool's UTF-8 entries
     * @param exact   needles before this index match a whole entry, and those from it on match anywhere inside one
     * @param found   set for each needle the pool holds
     */
    void parse(byte[][] needles, int exact, boolean[] found) {
        if (u4(0) != 0xCAFEBABE || u2(6) > LATEST_MAJOR) {
            throw malformed("no class file header this JDK reads");
        }
        count = u2(8);
        if (count > constants.length) {
            constants = new int[Math.max(constants.length * 2, count)];
        }
        // One bit for each exact needle's length, so most constants skip the comparison
        long lengths = 0;
        for (int i = 0; i < exact; i++) {
            lengths |= 1L << Math.min(needles[i].length, 63);
        }
        // The bytes a needle can start with
        boolean[] first = new boolean[256];
        for (int i = exact; i < needles.length; i++) {
            if (needles[i].length == 0) {
                found[i] = true;
            } else {
                first[needles[i][0] & 0xFF] = true;
            }
        }
        int offset = 10;
        for (int index = 1; index < count; index++) {
            constants[index] = offset;
            switch (u1(offset)) {
                case TAG_UTF8 -> {
                    int size = u2(offset + 1);
                    offset += 3;
                    if (size > length - offset) {
                        throw malformed("a UTF-8 constant runs past the end");
                    }
                    if ((lengths & 1L << Math.min(size, 63)) != 0) {
                        for (int i = 0; i < exact; i++) {
                            if (!found[i]
                                    && Arrays.equals(data, offset, offset + size, needles[i], 0, needles[i].length)) {
                                found[i] = true;
                            }
                        }
                    }
                    if (needles.length > exact) {
                        contains(offset, offset + size, needles, exact, first, found);
                    }
                    offset += size;
                }
                case TAG_LONG, TAG_DOUBLE -> {
                    offset += 9;
                    // Long and double take two indexes, and the second is unused
                    if (++index < count) {
                        constants[index] = 0;
                    }
                }
                case TAG_CLASS, TAG_STRING, TAG_METHOD_TYPE, TAG_MODULE, TAG_PACKAGE -> offset += 3;
                case TAG_METHOD_HANDLE -> offset += 4;
                case TAG_INTEGER, TAG_FLOAT, TAG_FIELDREF, TAG_METHODREF, TAG_INTERFACE_METHODREF, TAG_NAME_AND_TYPE,
                        TAG_DYNAMIC, TAG_INVOKE_DYNAMIC -> offset += 5;
                default -> throw malformed("unknown constant tag");
            }
        }
        // Access, class, superclass and interface count, then the interfaces
        header = offset;
        int position = offset + 8 + 2 * u2(offset + 6);
        fields = u2(position);
        position = members(position + 2, 0, fields);
        methods = u2(position);
        attributes = members(position + 2, fields, methods);
    }

    private void contains(int from, int to, byte[][] needles, int exact, boolean[] first, boolean[] found) {
        for (int i = from; i < to; i++) {
            if (!first[data[i] & 0xFF]) {
                continue;
            }
            for (int needle = exact; needle < needles.length; needle++) {
                if (!found[needle]
                        && needles[needle].length <= to - i
                        && Arrays.equals(data, i, i + needles[needle].length, needles[needle], 0,
                                needles[needle].length)) {
                    found[needle] = true;
                }
            }
        }
    }

    private int members(int position, int into, int size) {
        if (into + size > members.length) {
            members = Arrays.copyOf(members, Math.max(members.length * 2, into + size));
        }
        for (int i = 0; i < size; i++) {
            members[into + i] = position;
            position = skipAttributes(position + 6);
        }
        return position;
    }

    /**
     * @param position of an attribute count
     * @return the end of the attributes
     */
    int skipAttributes(int position) {
        int size = u2(position);
        position += 2;
        for (int i = 0; i < size; i++) {
            position = attributeEnd(position);
        }
        return position;
    }

    private int attributeEnd(int position) {
        int size = u4(position + 2);
        if (size < 0 || size > length - position - 6) {
            throw malformed("an attribute runs past the end");
        }
        return position + 6 + size;
    }

    /**
     * Reads the attributes of one element, checking every one's name and length.
     *
     * @param position of the attribute count
     * @param into     set to where each known attribute's payload starts, the first one winning, and 0 when absent
     * @param owner    {@link #METHOD} also bounds the code, and only {@link #CODE_ATTRIBUTE} takes local variable
     *                 tables
     */
    void attributes(int position, int[] into, int owner) {
        Arrays.fill(into, 0);
        int size = u2(position);
        position += 2;
        for (int i = 0; i < size; i++) {
            int name = utf8(u2(position));
            int end = attributeEnd(position);
            int payload = position + 6;
            int kind = attribute(name);
            if (kind >= 0) {
                if (into[kind] == 0) {
                    into[kind] = payload;
                }
                if (kind == CODE) {
                    // The JDK reads the code's length wherever the attribute is, and the rest only on a method
                    int codeLength = u4(payload + 4);
                    if (owner == METHOD) {
                        u2(payload + 8 + codeLength);
                    }
                } else if (kind >= LOCAL_VARIABLE_TABLE && owner != CODE_ATTRIBUTE) {
                    throw malformed("a local variable table outside code");
                }
            }
            position = end;
        }
    }

    private int attribute(int name) {
        int from = utf8Start(name);
        int size = utf8Length(name);
        for (int i = from; i < from + size; i++) {
            if (data[i] < 0) {
                return Arrays.asList(NAMES).indexOf(string(name));
            }
        }
        for (int kind = 0; kind < ATTRIBUTES; kind++) {
            if (Arrays.equals(data, from, from + size, NAME_BYTES[kind], 0, NAME_BYTES[kind].length)) {
                return kind;
            }
        }
        return -1;
    }

    int minor() {
        return u2(4);
    }

    int major() {
        return u2(6);
    }

    int access() {
        return u2(header);
    }

    /**
     * @return the UTF-8 constant naming the class
     */
    int thisName() {
        return className(u2(header + 2));
    }

    /**
     * @return the UTF-8 constant naming the superclass, or 0 without one
     */
    int superName() {
        int index = u2(header + 4);
        return index == 0 ? 0 : className(index);
    }

    int interfaces() {
        return u2(header + 6);
    }

    int interfaceName(int i) {
        return className(u2(header + 8 + 2 * i));
    }

    int fields() {
        return fields;
    }

    /**
     * @return the field's offset: access, name, descriptor and attribute count, two bytes each
     */
    int field(int i) {
        return members[i];
    }

    int methods() {
        return methods;
    }

    int method(int i) {
        return members[fields + i];
    }

    /**
     * @return the offset of the class's attribute count
     */
    int classAttributes() {
        return attributes;
    }

    int constants() {
        return count;
    }

    /**
     * @return the offset of the constant's tag
     */
    int constant(int index) {
        if (index <= 0 || index >= count || constants[index] == 0) {
            throw malformed("bad constant pool index");
        }
        return constants[index];
    }

    /**
     * @return 0 for the unusable slot after a long or double, else the constant's tag
     */
    int tag(int index) {
        return constants[index] == 0 ? 0 : data[constants[index]];
    }

    int constant(int index, int tag) {
        int offset = constant(index);
        if (data[offset] != tag) {
            throw malformed("wrong constant tag");
        }
        return offset;
    }

    /**
     * @return {@code index}, once it is a UTF-8 constant
     */
    int utf8(int index) {
        constant(index, TAG_UTF8);
        return index;
    }

    /**
     * @return the UTF-8 constant naming the class constant at {@code index}
     */
    int className(int index) {
        return utf8(u2(constant(index, TAG_CLASS) + 1));
    }

    /**
     * Checks a constant and every constant it refers to.
     */
    void check(int index) {
        int offset = constant(index);
        switch (data[offset]) {
            case TAG_CLASS, TAG_STRING, TAG_METHOD_TYPE, TAG_MODULE, TAG_PACKAGE -> utf8(u2(offset + 1));
            case TAG_FIELDREF, TAG_METHODREF, TAG_INTERFACE_METHODREF -> member(index);
            case TAG_NAME_AND_TYPE -> nameAndType(index);
            case TAG_METHOD_HANDLE -> member(u2(offset + 2));
            case TAG_DYNAMIC, TAG_INVOKE_DYNAMIC -> nameAndType(u2(offset + 3));
            default -> { }
        }
    }

    private void member(int index) {
        int offset = constant(index);
        int tag = data[offset];
        if (tag != TAG_FIELDREF && tag != TAG_METHODREF && tag != TAG_INTERFACE_METHODREF) {
            throw malformed("wrong constant tag");
        }
        className(u2(offset + 1));
        nameAndType(u2(offset + 3));
    }

    private void nameAndType(int index) {
        int offset = constant(index, TAG_NAME_AND_TYPE);
        utf8(u2(offset + 1));
        utf8(u2(offset + 3));
    }

    int utf8Start(int index) {
        return constants[index] + 3;
    }

    int utf8Length(int index) {
        return u2(constants[index] + 1);
    }

    String string(int utf8) {
        return decode(data, utf8Start(utf8), utf8Length(utf8));
    }

    /**
     * Throws when a UTF-8 constant isn't modified UTF-8.
     */
    void validate(int utf8) {
        int from = utf8Start(utf8);
        int to = from + utf8Length(utf8);
        for (int i = from; i < to; i++) {
            if (data[i] < 0) {
                decode(data, from, to - from);
                return;
            }
        }
    }

    /**
     * Reads modified UTF-8, where a plain 0 byte also stands for its char.
     */
    static String decode(byte[] bytes, int from, int size) {
        int to = from + size;
        int i = from;
        while (i < to && bytes[i] >= 0) {
            i++;
        }
        if (i == to) {
            return new String(bytes, from, size, StandardCharsets.ISO_8859_1);
        }
        char[] chars = new char[size];
        int length = 0;
        for (i = from; i < to;) {
            int c = bytes[i++] & 0xFF;
            if (c < 0x80) {
                chars[length++] = (char) c;
            } else if (c >> 5 == 0b110 && i < to && (bytes[i] & 0xC0) == 0x80) {
                chars[length++] = (char) ((c & 0x1F) << 6 | bytes[i++] & 0x3F);
            } else if (c >> 4 == 0b1110 && i + 1 < to && (bytes[i] & 0xC0) == 0x80 && (bytes[i + 1] & 0xC0) == 0x80) {
                chars[length++] = (char) ((c & 0x0F) << 12 | (bytes[i++] & 0x3F) << 6 | bytes[i++] & 0x3F);
            } else {
                throw malformed("malformed modified UTF-8");
            }
        }
        return new String(chars, 0, length);
    }

    int u1(int position) {
        if (position < 0 || position >= length) {
            throw malformed("truncated class file");
        }
        return data[position] & 0xFF;
    }

    int u2(int position) {
        if (position < 0 || position > length - 2) {
            throw malformed("truncated class file");
        }
        return (data[position] & 0xFF) << 8 | data[position + 1] & 0xFF;
    }

    int u4(int position) {
        return u2(position) << 16 | u2(position + 2);
    }

    long u8(int position) {
        return (long) u4(position) << 32 | u4(position + 4) & 0xFFFFFFFFL;
    }

    int next1() {
        return u1(at++);
    }

    int next2() {
        int value = u2(at);
        at += 2;
        return value;
    }

    /**
     * Reads a type annotation's target at {@link #at}.
     *
     * @param codeLength of the code the annotation is in, or -1 outside code, where no instruction can be a target
     * @return the target type over bits 32 to 39, its first index over bits 16 to 31 and its second below
     */
    long typeTarget(int codeLength) {
        int target = next1();
        int first = 0;
        int second = 0;
        switch (target) {
            // Type parameter of a class or method, or a method parameter
            case 0x00, 0x01, 0x16 -> first = next1();
            // Supertype or thrown type
            case 0x10, 0x17 -> first = next2();
            // Type parameter, then which of its bounds
            case 0x11, 0x12 -> {
                first = next1();
                second = next1();
            }
            // Field, return or receiver type
            case 0x13, 0x14, 0x15 -> { }
            // Local variable, with the code ranges it is live in
            case 0x40, 0x41 -> {
                for (int i = next2(); i > 0; i--) {
                    int start = next2();
                    label(start, codeLength);
                    label(start + next2(), codeLength);
                    first = next2();
                }
            }
            // Catch clause
            case 0x42 -> first = next2();
            // Instanceof, new or a method reference
            case 0x43, 0x44, 0x45, 0x46 -> label(first = next2(), codeLength);
            // Cast or type argument, with its index
            case 0x47, 0x48, 0x49, 0x4A, 0x4B -> {
                label(first = next2(), codeLength);
                second = next1();
            }
            default -> throw malformed("unknown type annotation target");
        }
        return (long) target << 32 | (long) first << 16 | second;
    }

    private static void label(int offset, int codeLength) {
        if (offset > codeLength) {
            throw malformed("a type annotation targets an instruction outside code");
        }
    }

    void skipAnnotations() {
        for (int i = next2(); i > 0; i--) {
            next2();
            elementStrings(null);
        }
    }

    /**
     * Every string value in the annotations at {@code position}, nested ones included.
     */
    void annotationStrings(int position, IntConsumer strings) {
        at = position;
        for (int i = next2(); i > 0; i--) {
            utf8(next2());
            elementStrings(strings);
        }
    }

    void parameterStrings(int position, IntConsumer strings) {
        at = position;
        for (int parameter = next1(); parameter > 0; parameter--) {
            for (int i = next2(); i > 0; i--) {
                utf8(next2());
                elementStrings(strings);
            }
        }
    }

    void typeAnnotationStrings(int position, int codeLength, IntConsumer strings) {
        at = position;
        for (int i = next2(); i > 0; i--) {
            typeTarget(codeLength);
            for (int step = next1(); step > 0; step--) {
                if (next1() > 3) {
                    throw malformed("unknown type path kind");
                }
                next1();
            }
            utf8(next2());
            elementStrings(strings);
        }
    }

    private void elementStrings(IntConsumer strings) {
        for (int i = next2(); i > 0; i--) {
            int name = next2();
            if (strings != null) {
                utf8(name);
            }
            valueStrings(strings);
        }
    }

    /**
     * The element value at {@link #at}. With null {@code strings} it is only skipped.
     */
    void valueStrings(IntConsumer strings) {
        int tag = next1();
        switch (tag) {
            case 'B', 'C', 'I', 'S', 'Z', 'D', 'F', 'J', 'c' -> {
                int index = next2();
                if (strings != null) {
                    constant(index, switch (tag) {
                        case 'D' -> TAG_DOUBLE;
                        case 'F' -> TAG_FLOAT;
                        case 'J' -> TAG_LONG;
                        case 'c' -> TAG_UTF8;
                        default -> TAG_INTEGER;
                    });
                }
            }
            case 's' -> {
                int index = next2();
                if (strings != null) {
                    strings.accept(utf8(index));
                }
            }
            case 'e' -> {
                int type = next2();
                int name = next2();
                if (strings != null) {
                    utf8(type);
                    utf8(name);
                }
            }
            case '@' -> {
                int type = next2();
                if (strings != null) {
                    utf8(type);
                }
                elementStrings(strings);
            }
            case '[' -> {
                for (int i = next2(); i > 0; i--) {
                    valueStrings(strings);
                }
            }
            default -> throw malformed("unknown annotation value tag");
        }
    }

    static IllegalArgumentException malformed(String why) {
        return new IllegalArgumentException(why);
    }

}
