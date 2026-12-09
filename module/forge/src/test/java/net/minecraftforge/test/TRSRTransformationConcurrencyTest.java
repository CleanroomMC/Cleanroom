package net.minecraftforge.test;

import net.minecraftforge.common.model.TRSRTransformation;
import org.junit.jupiter.api.Test;

import javax.vecmath.AxisAngle4f;
import javax.vecmath.Matrix4f;
import javax.vecmath.Quat4f;
import javax.vecmath.Vector3f;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class TRSRTransformationConcurrencyTest
{
    private static final int THREADS = 8;

    private static Matrix4f matrix()
    {
        Quat4f rotation = new Quat4f();
        rotation.set(new AxisAngle4f(0.3f, 0.8f, 0.5f, 1.1f));
        return TRSRTransformation.mul(new Vector3f(0.25f, -0.5f, 1f), rotation, new Vector3f(1.5f, 0.75f, 2f), null);
    }

    private static String read(TRSRTransformation transformation)
    {
        Vector3f normal = new Vector3f(0.2f, 0.9f, -0.4f);
        transformation.transformNormal(normal);
        return transformation.getTranslation() + " " + transformation.getLeftRot() + " " + transformation.getScale() + " " + transformation.getRightRot() + " " + normal;
    }

    @Test
    public void sharedInstancesDecomposeTheSameOnEveryThread() throws Exception
    {
        Matrix4f matrix = matrix();
        String expected = read(new TRSRTransformation(matrix));
        CyclicBarrier start = new CyclicBarrier(THREADS);
        try (ExecutorService executor = Executors.newFixedThreadPool(THREADS))
        {
            for (int round = 0; round < 2_000; round++)
            {
                TRSRTransformation shared = new TRSRTransformation(matrix);
                List<Future<String>> reads = new ArrayList<>();
                for (int i = 0; i < THREADS; i++)
                {
                    reads.add(executor.submit(() ->
                    {
                        start.await();
                        return read(shared);
                    }));
                }
                for (Future<String> read : reads)
                {
                    assertEquals(expected, read.get());
                }
            }
        }
    }
}
