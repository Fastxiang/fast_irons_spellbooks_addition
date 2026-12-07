package com.main.fast_irons_spellbooks_addition.client;

import com.main.fast_irons_spellbooks_addition.FastIronsSpellbooksAddition;
import com.google.gson.JsonArray;
import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.FaceInfo;
import net.minecraft.client.renderer.block.model.ItemOverrides;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.Material;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.ModelState;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraftforge.client.model.BakedModelWrapper;
import net.minecraftforge.client.model.IModelBuilder;
import net.minecraftforge.client.model.geometry.IGeometryBakingContext;
import net.minecraftforge.client.model.geometry.IGeometryLoader;
import net.minecraftforge.client.model.geometry.SimpleUnbakedGeometry;
import net.minecraftforge.client.model.pipeline.QuadBakingVertexConsumer;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 大剑的模型加载器。
 *
 * <p>直接读 Blockbench 导出的 {@code greatsword_collection.bbmodel}，把里面每一把剑的
 * cube 展开成 quad，绕开原版 JSON 模型只支持长方体、不能带旋转的限制。
 * 代码搬运自「大剑集」，只改了包名与资源路径。</p>
 *
 * <p>模型以「握把皮革上 68% 处」为原点烘焙，所以第一人称/第三人称都是按手掌位置对齐的。</p>
 */
final class GreatswordGeometry extends SimpleUnbakedGeometry<GreatswordGeometry> {
    private final CollectionModel collection;
    private final JsonObject sword;
    private final Vector3f grip;
    private final float gripOffset;

    private GreatswordGeometry(CollectionModel collection, JsonObject sword) {
        this.collection = collection;
        this.sword = sword;
        this.grip = vector(sword, "origin");
        this.gripOffset = findGripHeight(collection, sword) - grip.y();
        grip.y += gripOffset;
    }

    private static float findGripHeight(CollectionModel collection, JsonObject sword) {
        for (JsonElement child : sword.getAsJsonArray("children")) {
            if (!child.isJsonObject()) continue;
            JsonObject group = child.getAsJsonObject();
            if (!group.get("name").getAsString().endsWith("_Grip")) continue;
            for (JsonElement part : group.getAsJsonArray("children")) {
                JsonObject cube = collection.cubes.get(part.getAsString());
                if (cube.get("name").getAsString().equals("Leather grip")) {
                    float bottom = vector(cube, "from").y();
                    float top = vector(cube, "to").y();
                    return bottom + (top - bottom) * 0.68F;
                }
            }
        }
        throw new JsonParseException("Missing grip in " + sword.get("name").getAsString());
    }

    @Override
    public BakedModel bake(IGeometryBakingContext context, ModelBaker baker,
            Function<Material, TextureAtlasSprite> sprites, ModelState state, ItemOverrides overrides, ResourceLocation id) {
        BakedModel model = super.bake(context, baker, sprites, state, overrides, id);
        boolean guarding = id.getPath().endsWith("_guard");
        return new BakedModelWrapper<BakedModel>(model) {
            @Override
            public BakedModel applyTransform(ItemDisplayContext display, PoseStack pose, boolean leftHand) {
                if (display.firstPerson()) {
                    // The first-person renderer already put the model at the palm.
                    pose.scale(GreatswordRender.VIEW_SCALE, GreatswordRender.VIEW_SCALE, GreatswordRender.VIEW_SCALE);
                } else if (display == ItemDisplayContext.THIRD_PERSON_LEFT_HAND
                        || display == ItemDisplayContext.THIRD_PERSON_RIGHT_HAND) {
                    float side = leftHand ? -1.0F : 1.0F;
                    pose.mulPose(Axis.ZP.rotationDegrees(side * (guarding ? 76.0F : -11.0F)));
                    pose.mulPose(Axis.XP.rotationDegrees(guarding ? 20.0F : 28.0F));
                    pose.scale(0.70F, 0.70F, 0.70F);
                } else {
                    model.applyTransform(display, pose, leftHand);
                    // Preserve the original framing outside either hand.
                    pose.translate(0.0F, gripOffset / 16.0F, 0.0F);
                }
                return this;
            }
        };
    }

    @Override
    protected void addQuads(IGeometryBakingContext context, IModelBuilder<?> builder, ModelBaker baker,
            Function<Material, TextureAtlasSprite> sprites, ModelState state, ResourceLocation id) {
        TextureAtlasSprite sprite = sprites.apply(context.getMaterial("blade"));
        QuadBakingVertexConsumer consumer = new QuadBakingVertexConsumer(builder::addUnculledFace);
        consumer.setSprite(sprite);
        consumer.setTintIndex(-1);
        consumer.setShade(true);
        bakeGroup(sword, consumer, sprite);
    }

    private void bakeGroup(JsonObject group, QuadBakingVertexConsumer consumer, TextureAtlasSprite sprite) {
        for (JsonElement child : group.getAsJsonArray("children")) {
            if (child.isJsonObject()) {
                bakeGroup(child.getAsJsonObject(), consumer, sprite);
            } else {
                bakeCube(collection.cubes.get(child.getAsString()), consumer, sprite);
            }
        }
    }

    private void bakeCube(JsonObject cube, QuadBakingVertexConsumer consumer, TextureAtlasSprite sprite) {
        Vector3f from = vector(cube, "from");
        Vector3f to = vector(cube, "to");
        Vector3f pivot = vector(cube, "origin");
        Vector3f angles = vector(cube, "rotation").mul((float) (Math.PI / 180.0));
        Quaternionf rotation = new Quaternionf().rotateZYX(angles.z(), angles.y(), angles.x());
        float[] bounds = new float[6];
        bounds[FaceInfo.Constants.MIN_X] = from.x();
        bounds[FaceInfo.Constants.MIN_Y] = from.y();
        bounds[FaceInfo.Constants.MIN_Z] = from.z();
        bounds[FaceInfo.Constants.MAX_X] = to.x();
        bounds[FaceInfo.Constants.MAX_Y] = to.y();
        bounds[FaceInfo.Constants.MAX_Z] = to.z();

        JsonObject faces = cube.getAsJsonObject("faces");
        for (Direction direction : Direction.values()) {
            JsonObject face = faces.getAsJsonObject(direction.getName());
            if (face == null || !face.has("texture") || face.get("texture").isJsonNull()) {
                continue;
            }
            JsonArray uv = face.getAsJsonArray("uv");
            Vector3f normal = new Vector3f(direction.getStepX(), direction.getStepY(), direction.getStepZ()).rotate(rotation);
            consumer.setDirection(Direction.getNearest(normal.x(), normal.y(), normal.z()));
            FaceInfo vertices = FaceInfo.fromFacing(direction);
            for (int corner = 0; corner < 4; corner++) {
                FaceInfo.VertexInfo vertex = vertices.getVertexInfo(corner);
                Vector3f position = new Vector3f(bounds[vertex.xFace], bounds[vertex.yFace], bounds[vertex.zFace])
                        .sub(pivot).rotate(rotation).add(pivot).sub(grip).mul(1.0F / 16.0F).add(0.5F, 0.5F, 0.5F);
                float u = sprite.getU(16.0 * uv.get(corner < 2 ? 0 : 2).getAsFloat() / collection.width);
                float v = sprite.getV(16.0 * uv.get(corner == 0 || corner == 3 ? 1 : 3).getAsFloat() / collection.height);
                consumer.vertex(position.x(), position.y(), position.z()).color(255, 255, 255, 255)
                        .uv(u, v).uv2(0, 0).normal(normal.x(), normal.y(), normal.z()).endVertex();
            }
        }
    }

    private static Vector3f vector(JsonObject object, String key) {
        JsonArray values = object.getAsJsonArray(key);
        return new Vector3f(values.get(0).getAsFloat(), values.get(1).getAsFloat(), values.get(2).getAsFloat());
    }

    static final class Loader implements IGeometryLoader<GreatswordGeometry> {
        private static final String SOURCE =
                "/assets/" + FastIronsSpellbooksAddition.MODID + "/models/source/greatsword_collection.bbmodel";
        private CollectionModel collection;

        @Override
        public synchronized GreatswordGeometry read(JsonObject json, JsonDeserializationContext context) {
            if (collection == null) {
                collection = loadCollection();
            }
            String style = json.get("style").getAsString();
            JsonObject sword = collection.swords.get(style);
            if (sword == null) {
                throw new JsonParseException("Unknown greatsword style: " + style);
            }
            return new GreatswordGeometry(collection, sword);
        }

        private static CollectionModel loadCollection() {
            try (InputStream data = GreatswordGeometry.class.getResourceAsStream(SOURCE)) {
                if (data == null) {
                    throw new JsonParseException("Missing greatsword collection model: " + SOURCE);
                }
                JsonObject model = JsonParser.parseReader(new InputStreamReader(data, StandardCharsets.UTF_8)).getAsJsonObject();
                Map<String, JsonObject> cubes = new HashMap<>();
                for (JsonElement element : model.getAsJsonArray("elements")) {
                    JsonObject cube = element.getAsJsonObject();
                    cubes.put(cube.get("uuid").getAsString(), cube);
                }
                Map<String, JsonObject> swords = new HashMap<>();
                for (JsonElement element : model.getAsJsonArray("outliner")) {
                    JsonObject sword = element.getAsJsonObject();
                    swords.put(sword.get("name").getAsString(), sword);
                }
                JsonObject resolution = model.getAsJsonObject("resolution");
                return new CollectionModel(Map.copyOf(cubes), Map.copyOf(swords),
                        resolution.get("width").getAsInt(), resolution.get("height").getAsInt());
            } catch (IOException exception) {
                throw new JsonParseException("Could not read greatsword collection model", exception);
            }
        }
    }

    private record CollectionModel(Map<String, JsonObject> cubes, Map<String, JsonObject> swords, int width, int height) {}
}
