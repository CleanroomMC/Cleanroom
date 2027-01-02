/*
 * Minecraft Forge
 * Copyright (c) 2016-2020.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation version 2.1
 * of the License.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301  USA
 */

package net.minecraftforge.fml.common.asm.transformers;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import com.cleanroommc.cleanroom.boot.SideStripping;
import com.cleanroommc.cleanroom.boot.transform.PoolFilter;
import com.cleanroommc.cleanroom.util.ExposeToUserdev;

import net.minecraft.launchwrapper.IClassTransformer;
import net.minecraftforge.fml.relauncher.FMLLaunchHandler;
import net.minecraftforge.fml.relauncher.SideOnly;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;

@ExposeToUserdev
public class SideTransformer implements IClassTransformer
{
    private static final String SIDE = FMLLaunchHandler.side().name();
    private static final boolean DEBUG = false;
    private static final PoolFilter SIDE_ONLY = PoolFilter.containsUtf8(OtherSide.SIDE_ONLY);
    @Override
    public byte[] transform(String name, String transformedName, byte[] bytes)
    {
        if (bytes == null) { return null; }

        if (!SIDE_ONLY.matches(bytes)) { return bytes; }

        ClassReader classReader = new ClassReader(bytes);
        OtherSide otherSide = new OtherSide();
        classReader.accept(otherSide, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        if (!otherSide.found) { return bytes; }

        ClassNode classNode = new ClassNode();
        classReader.accept(classNode, 0);

        if (remove(classNode.visibleAnnotations, SIDE))
        {
            if (DEBUG)
            {
                System.out.printf("Attempted to load class %s/%s for invalid side %s%n", name, transformedName, SIDE);
            }
            throw new RuntimeException(String.format("Attempted to load class %s/%s for invalid side %s", name, transformedName, SIDE));
        }

        boolean stripped = false;
        Iterator<FieldNode> fields = classNode.fields.iterator();
        while(fields.hasNext())
        {
            FieldNode field = fields.next();
            if (remove(field.visibleAnnotations, SIDE))
            {
                stripped = true;
                if (DEBUG)
                {
                    System.out.printf("Removing Field: %s.%s%n", classNode.name, field.name);
                }
                fields.remove();
            }
        }

        List<MethodNode> removed = new ArrayList<>();
        Iterator<MethodNode> methods = classNode.methods.iterator();
        while(methods.hasNext())
        {
            MethodNode method = methods.next();
            if (remove(method.visibleAnnotations, SIDE))
            {
                stripped = true;
                if (DEBUG)
                {
                    System.out.printf("Removing Method: %s.%s%s%n", classNode.name, method.name, method.desc);
                }
                methods.remove();
                removed.add(method);
            }
        }

        SideStripping.dropLambdas(classNode, removed);

        if (!stripped)
        {
            return bytes;
        }

        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        classNode.accept(writer);
        return writer.toByteArray();
    }

    private boolean remove(List<AnnotationNode> anns, String side)
    {
        String only = SideStripping.sideOnly(anns);
        return only != null && !only.equals(side);
    }

    /**
     * Finds whether the class, a field or a method is visibly annotated {@code @SideOnly} for the other side, without
     * reading any code.
     */
    private static final class OtherSide extends ClassVisitor {
        private static final String SIDE_ONLY = Type.getDescriptor(SideOnly.class);

        private final AnnotationVisitor value = new AnnotationVisitor(Opcodes.ASM9) {
            @Override
            public void visitEnum(String name, String descriptor, String side)
            {
                if ("value".equals(name) && !side.equals(SIDE))
                {
                    found = true;
                }
            }
        };
        private final FieldVisitor field = new FieldVisitor(Opcodes.ASM9) {
            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible)
            {
                return OtherSide.this.visitAnnotation(descriptor, visible);
            }
        };
        private final MethodVisitor method = new MethodVisitor(Opcodes.ASM9) {
            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible)
            {
                return OtherSide.this.visitAnnotation(descriptor, visible);
            }
        };

        private boolean found;

        OtherSide()
        {
            super(Opcodes.ASM9);
        }

        @Override
        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible)
        {
            return visible && SIDE_ONLY.equals(descriptor) ? value : null;
        }

        @Override
        public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object constant)
        {
            return field;
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions)
        {
            return method;
        }
    }
}
