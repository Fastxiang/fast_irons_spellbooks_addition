package com.main.fast_irons_spellbooks_addition.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.logging.LogUtils;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import org.slf4j.Logger;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * 由 {@code tools/bbmodel_to_effect.py} 从 .bbmodel 转出来的效果模型：几何 + 线性关键帧动画。
 *
 * <p>运行时不解析 .bbmodel 本身，只读转换后的 JSON（顶点已经烘好、UV 归一化、元素自带旋转已并进顶点），
 * 骨骼动画按 bbmodel 的语义在 pivot 上做「平移 → 旋转 → 缩放 → 平移回去」，和 Blockbench 里的预览一致。</p>
 *
 * <h2>坐标</h2>
 * <p>JSON 里的坐标仍然是 bbmodel 的模型单位（16 单位 = 1 格），渲染时统一乘 {@code unitsToBlocks}。
 * bbmodel 与 Minecraft 的朝向一致（Y 朝上、-Z 朝北），所以不需要翻轴。</p>
 *
 * <h2>渲染类型</h2>
 * <p>贴图是硬边像素画、alpha 只有 0 / 255，用 {@code entityCutoutNoCull}：不吃光照（顶点写了 FULL_BRIGHT）、
 * 不剔除背面，也就不存在半透明排序的闪烁。</p>
 */
public final class BbModel {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** 一个四边形（三角面在转换时已复制末顶点补齐） */
    public static final class Face {
        final float[] pos;   // 4 顶点 × xyz
        final float[] uv;    // 4 顶点 × uv
        final float nx, ny, nz;

        Face(float[] pos, float[] uv, float nx, float ny, float nz) {
            this.pos = pos;
            this.uv = uv;
            this.nx = nx;
            this.ny = ny;
            this.nz = nz;
        }
    }

    /** 一根骨骼：pivot 是 bbmodel 里的 origin，faces 是已经并进来的静态几何 */
    public static final class Bone {
        final String name;
        final float px, py, pz;
        final Face[] faces;

        Bone(String name, float px, float py, float pz, Face[] faces) {
            this.name = name;
            this.px = px;
            this.py = py;
            this.pz = pz;
            this.faces = faces;
        }
    }

    /** 一个关键帧：时间（秒）+ 三个分量 */
    private static final class Key {
        final float time, x, y, z;

        Key(float time, float x, float y, float z) {
            this.time = time;
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    public final ResourceLocation texture;
    public final Bone[] bones;
    public final float length;
    /** bone -> (position / rotation / scale) -> 关键帧 */
    private final Map<String, Map<String, Key[]>> channels;

    private BbModel(ResourceLocation texture, Bone[] bones, float length, Map<String, Map<String, Key[]>> channels) {
        this.texture = texture;
        this.bones = bones;
        this.length = length;
        this.channels = channels;
    }

    // ------------------------------------------------------------ 加载

    /**
     * @param location 模型 JSON 的位置，形如 {@code fast_irons_spellbooks_addition:effect/explosion_ritual.json}
     * @param texture  模型使用的贴图（JSON 里的 texture 字段只作记录，实际以这里为准）
     */
    public static BbModel load(ResourceLocation location, ResourceLocation texture) {
        try {
            Resource resource = Minecraft.getInstance().getResourceManager().getResource(location).orElse(null);
            if (resource == null) {
                LOGGER.error("找不到效果模型 {}", location);
                return null;
            }
            JsonObject root;
            try (InputStreamReader reader = new InputStreamReader(resource.open(), StandardCharsets.UTF_8)) {
                root = JsonParser.parseReader(reader).getAsJsonObject();
            }

            JsonArray boneArray = root.getAsJsonArray("bones");
            Bone[] bones = new Bone[boneArray.size()];
            for (int i = 0; i < boneArray.size(); i++) {
                JsonObject bone = boneArray.get(i).getAsJsonObject();
                JsonArray pivot = bone.getAsJsonArray("pivot");
                JsonArray faceArray = bone.getAsJsonArray("faces");
                Face[] faces = new Face[faceArray.size()];
                for (int f = 0; f < faceArray.size(); f++) {
                    JsonObject face = faceArray.get(f).getAsJsonObject();
                    faces[f] = new Face(
                            floats(face.getAsJsonArray("p"), 12),
                            floats(face.getAsJsonArray("uv"), 8),
                            face.getAsJsonArray("n").get(0).getAsFloat(),
                            face.getAsJsonArray("n").get(1).getAsFloat(),
                            face.getAsJsonArray("n").get(2).getAsFloat()
                    );
                }
                bones[i] = new Bone(
                        bone.get("name").getAsString(),
                        pivot.get(0).getAsFloat(), pivot.get(1).getAsFloat(), pivot.get(2).getAsFloat(),
                        faces
                );
            }

            JsonObject animation = root.getAsJsonObject("animation");
            float length = animation.get("length").getAsFloat();
            Map<String, Map<String, Key[]>> channels = new HashMap<>();
            for (Map.Entry<String, JsonElement> boneEntry : animation.getAsJsonObject("bones").entrySet()) {
                Map<String, Key[]> perBone = new HashMap<>();
                for (Map.Entry<String, JsonElement> channelEntry : boneEntry.getValue().getAsJsonObject().entrySet()) {
                    JsonArray keys = channelEntry.getValue().getAsJsonArray();
                    Key[] parsed = new Key[keys.size()];
                    for (int k = 0; k < keys.size(); k++) {
                        JsonArray key = keys.get(k).getAsJsonArray();
                        parsed[k] = new Key(
                                key.get(0).getAsFloat(), key.get(1).getAsFloat(),
                                key.get(2).getAsFloat(), key.get(3).getAsFloat()
                        );
                    }
                    perBone.put(channelEntry.getKey(), parsed);
                }
                channels.put(boneEntry.getKey(), perBone);
            }
            return new BbModel(texture, bones, length, channels);
        } catch (Exception e) {
            LOGGER.error("读取效果模型 {} 失败", location, e);
            return null;
        }
    }

    private static float[] floats(JsonArray array, int size) {
        float[] out = new float[size];
        for (int i = 0; i < size; i++) {
            out[i] = array.get(i).getAsFloat();
        }
        return out;
    }

    // ------------------------------------------------------------ 动画

    /** 线性插值取某一帧的值；没有关键帧时用 {@code def} */
    private void sample(String bone, String channel, float time, float[] out, float dx, float dy, float dz) {
        Map<String, Key[]> perBone = channels.get(bone);
        Key[] keys = perBone == null ? null : perBone.get(channel);
        if (keys == null || keys.length == 0) {
            out[0] = dx;
            out[1] = dy;
            out[2] = dz;
            return;
        }
        if (time <= keys[0].time) {
            out[0] = keys[0].x;
            out[1] = keys[0].y;
            out[2] = keys[0].z;
            return;
        }
        Key last = keys[keys.length - 1];
        if (time >= last.time) {
            out[0] = last.x;
            out[1] = last.y;
            out[2] = last.z;
            return;
        }
        for (int i = 0; i < keys.length - 1; i++) {
            Key a = keys[i];
            Key b = keys[i + 1];
            if (time >= a.time && time <= b.time) {
                float f = b.time == a.time ? 0.0F : (time - a.time) / (b.time - a.time);
                out[0] = a.x + (b.x - a.x) * f;
                out[1] = a.y + (b.y - a.y) * f;
                out[2] = a.z + (b.z - a.z) * f;
                return;
            }
        }
    }

    // ------------------------------------------------------------ 绘制

    /**
     * @param time          动画时间（秒），超过 {@link #length} 就停在最后一帧
     * @param unitsToBlocks 1 个模型单位等于多少格，正常填 {@code 1/16 * 整体缩放}
     */
    public void render(PoseStack poseStack, MultiBufferSource bufferSource, float time, float unitsToBlocks) {
        VertexConsumer consumer = bufferSource.getBuffer(RenderType.entityCutoutNoCull(texture));
        float t = Math.min(time, length);

        float[] position = new float[3];
        float[] rotation = new float[3];
        float[] scale = new float[3];

        poseStack.pushPose();
        poseStack.scale(unitsToBlocks, unitsToBlocks, unitsToBlocks);

        for (Bone bone : bones) {
            sample(bone.name, "position", t, position, 0.0F, 0.0F, 0.0F);
            sample(bone.name, "rotation", t, rotation, 0.0F, 0.0F, 0.0F);
            sample(bone.name, "scale", t, scale, 1.0F, 1.0F, 1.0F);
            if (scale[0] <= 0.0F || scale[1] <= 0.0F || scale[2] <= 0.0F) {
                continue;
            }

            poseStack.pushPose();
            poseStack.translate(bone.px + position[0], bone.py + position[1], bone.pz + position[2]);
            poseStack.mulPose(Axis.ZP.rotationDegrees(rotation[2]));
            poseStack.mulPose(Axis.YP.rotationDegrees(rotation[1]));
            poseStack.mulPose(Axis.XP.rotationDegrees(rotation[0]));
            poseStack.scale(scale[0], scale[1], scale[2]);
            poseStack.translate(-bone.px, -bone.py, -bone.pz);

            PoseStack.Pose pose = poseStack.last();
            for (Face face : bone.faces) {
                for (int i = 0; i < 4; i++) {
                    consumer.vertex(pose.pose(), face.pos[i * 3], face.pos[i * 3 + 1], face.pos[i * 3 + 2])
                            .color(255, 255, 255, 255)
                            .uv(face.uv[i * 2], face.uv[i * 2 + 1])
                            .overlayCoords(OverlayTexture.NO_OVERLAY)
                            .uv2(LightTexture.FULL_BRIGHT)
                            .normal(pose.normal(), face.nx, face.ny, face.nz)
                            .endVertex();
                }
            }
            poseStack.popPose();
        }

        poseStack.popPose();
    }
}
