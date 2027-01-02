package net.minecraftforge.test;

import net.minecraft.client.resources.SimpleResource;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.model.obj.OBJModel;
import net.minecraftforge.common.model.TRSRTransformation;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

public class OBJFaceBakeTest
{
    // two faces sharing an edge, with no texture coordinates
    private static final String OBJ = "v 0 0 0\nv 1 0 0\nv 1 1 0\nv 0 1 0\nv 2 0 0\nv 2 1 0\nf 1 2 3 4\nf 2 5 6 3\n";

    @Test
    public void bakesDefaultUVsWithoutTouchingSharedVertices() throws Exception
    {
        OBJModel model = new OBJModel.Parser(new SimpleResource(
            "test", new ResourceLocation("test", "models/block/shared.obj"),
            new ByteArrayInputStream(OBJ.getBytes(StandardCharsets.UTF_8)), null, null
        ), null).parse();
        List<OBJModel.Face> faces = new ArrayList<>(model.getMatLib().getGroups().get(OBJModel.Group.DEFAULT_NAME).getFaces());

        // another model sharing these vertices may bake the second face first
        for (OBJModel.Face face : List.of(faces.get(1), faces.get(0), faces.get(1)))
        {
            OBJModel.Vertex[] baked = face.bake(TRSRTransformation.identity()).getVertices();
            for (int i = 0; i < baked.length; i++)
            {
                OBJModel.TextureCoordinate expected = OBJModel.TextureCoordinate.getDefaultUVs()[i];
                assertEquals(expected.u, baked[i].getTextureCoordinate().u);
                assertEquals(expected.v, baked[i].getTextureCoordinate().v);
            }
        }
        for (OBJModel.Face face : faces)
        {
            for (OBJModel.Vertex vertex : face.getVertices())
            {
                assertFalse(vertex.hasTextureCoordinate());
            }
        }
    }
}
