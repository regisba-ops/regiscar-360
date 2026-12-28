package com.regiscar.cam360;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.SurfaceTexture;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLUtils;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Real-time 60 FPS OpenGL ES 2.0 Automotive 360° AVM Image Stitching Engine.
 *
 * Implements the full 5-stage surround-view pipeline directly on the GPU:
 *  1. 2x2 Quad-Grid Sampling (Camera2 GridCamera, USB DVR 2x2 MP4, or Built-in Fisheye Test Grid)
 *     + Live NV21 Y/UV GPU texture pipeline for OEM AVM SharedMemory Bridge (AMapService).
 *  2. Radial Fisheye Undistortion (polynomial k1/k2 radial remap).
 *  3. Inverse Perspective Mapping (IPM) ground-plane projection for Top-Down Bird's-Eye View.
 *  4. 3D Curved Bowl Mesh (flat ground around vehicle + smooth parabolic side walls for 3D orbit).
 *  5. 4-Corner Diagonal Seam Alpha-Feathering Blending & Exposure Equalization.
 */
public class StitchBowlRenderer {

    public static final int FEED_NONE = 0;         // Studio 3D (no camera stitching)
    public static final int FEED_OES_2X2 = 1;      // Hardware SurfaceTexture (Camera2 2x2 or DVR 2x2 MP4)
    public static final int FEED_YUV_SINGLE = 2;   // Live NV21 Y+UV stream from AVM AMapService Bridge
    public static final int FEED_DEMO_2X2 = 3;     // Built-in 4-camera fisheye test grid (live shader verification)

    private static final String BOWL_VERT =
            "uniform mat4 uMVP;\n" +
            "uniform float uBowlHeight;\n" +
            "attribute vec3 aPos;\n" +
            "varying vec3 vWorld;\n" +
            "void main() {\n" +
            "  vec3 p = vec3(aPos.x, aPos.y * uBowlHeight, aPos.z);\n" +
            "  vWorld = p;\n" +
            "  gl_Position = uMVP * vec4(p, 1.0);\n" +
            "}\n";

    // Flat 2D Orthographic Calibration Plane vertex shader (1:1 exact worldX/worldY <-> screen pixels)
    private static final String CALIB_PLANE_VERT =
            "uniform vec2 uWorldSpan;\n" +
            "attribute vec2 aPos;\n" +
            "varying vec3 vWorld;\n" +
            "void main() {\n" +
            "  vWorld = vec3(aPos.x * uWorldSpan.x, 0.0, -aPos.y * uWorldSpan.y);\n" +
            "  gl_Position = vec4(aPos, 0.0, 1.0);\n" +
            "}\n";

    // 4-Corner Projective Homography Image Stitching shader (each camera mapped by its 4 X/Y corner handles!)
    private static String makeQuadHomographyFrag(boolean isOes) {
        String ext = isOes ? "#extension GL_OES_EGL_image_external : require\n" : "";
        String sampler = isOes ? "samplerExternalOES" : "sampler2D";
        return ext +
                "precision highp float;\n" +
                "uniform " + sampler + " uTex;\n" +
                "uniform mat3 uH0;\n" +
                "uniform mat3 uH1;\n" +
                "uniform mat3 uH2;\n" +
                "uniform mat3 uH3;\n" +
                "uniform vec4 uCamMask;\n" +    // 1.0 = visible, 0.0 = hidden (F, R, L, Ri)
                "uniform vec4 uCamK1;\n" +      // Per-camera radial fisheye k1
                "uniform vec4 uFlipXCam;\n" +   // Per-camera horizontal mirror
                "uniform vec4 uFlipYCam;\n" +   // Per-camera vertical flip
                "uniform float uSeamBlend;\n" +
                "uniform float uExposure;\n" +
                "uniform float uCrop;\n" +
                "uniform float uLayout1x4;\n" +
                "uniform float uFlipY;\n" +
                "uniform vec4 uQuadMap;\n" +
                "uniform float uXrayMode;\n" +  // 1.0 = 50/50 overlap X-ray for alignment, 0.0 = smooth feather blend
                "uniform float uShowGrid;\n" +  // 1.0 = overlay subtle 1.0-unit metric grid
                "uniform float uFlatCalib;\n" + // 1.0 = calibration lab (no vignette/under-chassis darkening)
                "varying vec3 vWorld;\n" +
                "\n" +
                "vec2 mapQuadUvH(float qIdx, vec2 localUv) {\n" +
                "  vec2 uvIn = vec2(localUv.x, (uFlipY > 0.5) ? (1.0 - localUv.y) : localUv.y);\n" +
                "  vec2 c = clamp(uvIn, vec2(uCrop), vec2(1.0 - uCrop));\n" +
                "  if (uLayout1x4 > 0.5) {\n" +
                "    return vec2(c.x, (qIdx + c.y) * 0.25);\n" +
                "  }\n" +
                "  float col = mod(qIdx, 2.0);\n" +
                "  float row = floor(qIdx * 0.5);\n" +
                "  return vec2(col * 0.5 + c.x * 0.5, row * 0.5 + c.y * 0.5);\n" +
                "}\n" +
                "\n" +
                "vec4 sampleHomographyCam(mat3 H, vec2 worldXY, float qIdx, float k1, float fx, float fy, out float weight) {\n" +
                "  vec3 q = H * vec3(worldXY.x, worldXY.y, 1.0);\n" +
                "  if (q.z <= 0.0001) { weight = 0.0; return vec4(0.0); }\n" +
                "  vec2 uv = q.xy / q.z;\n" +
                "  if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) { weight = 0.0; return vec4(0.0); }\n" +
                "  vec2 edge = min(uv, 1.0 - uv);\n" +
                "  float dEdge = min(edge.x, edge.y);\n" +
                "  if (uXrayMode > 0.5) {\n" +
                "    weight = smoothstep(0.0, 0.008, dEdge);\n" +
                "  } else {\n" +
                "    float bw = max(0.02, uSeamBlend * 0.85);\n" +
                "    weight = smoothstep(0.0, bw, dEdge);\n" +
                "  }\n" +
                "  vec2 camUv = vec2((fx > 0.5) ? (1.0 - uv.x) : uv.x, (fy > 0.5) ? (1.0 - uv.y) : uv.y);\n" +
                "  vec2 centered = (camUv - 0.5) * 2.0;\n" +
                "  float r2 = dot(centered, centered);\n" +
                "  float denom = max(0.35, 1.0 + k1 * r2 + (0.28 * k1) * r2 * r2);\n" +
                "  vec2 warpedUv = (centered / denom) * 0.5 + 0.5;\n" +
                "  return texture2D(uTex, mapQuadUvH(qIdx, warpedUv));\n" +
                "}\n" +
                "\n" +
                "void main() {\n" +
                "  float bowlExt = (uFlatCalib > 0.5) ? 1.0 : (1.0 + max(0.0, vWorld.y) * 0.14);\n" +
                "  vec2 worldXY = vec2(vWorld.x, -vWorld.z) * bowlExt;\n" +
                "  vec3 sumRgb = vec3(0.0);\n" +
                "  float sumW = 0.0;\n" +
                "  float w;\n" +
                "  if (uCamMask.x > 0.5) {\n" +
                "    vec4 c0 = sampleHomographyCam(uH0, worldXY, uQuadMap.x, uCamK1.x, uFlipXCam.x, uFlipYCam.x, w);\n" +
                "    sumRgb += c0.rgb * w; sumW += w;\n" +
                "  }\n" +
                "  if (uCamMask.y > 0.5) {\n" +
                "    vec4 c1 = sampleHomographyCam(uH1, worldXY, uQuadMap.y, uCamK1.y, uFlipXCam.y, uFlipYCam.y, w);\n" +
                "    sumRgb += c1.rgb * w; sumW += w;\n" +
                "  }\n" +
                "  if (uCamMask.z > 0.5) {\n" +
                "    vec4 c2 = sampleHomographyCam(uH2, worldXY, uQuadMap.z, uCamK1.z, uFlipXCam.z, uFlipYCam.z, w);\n" +
                "    sumRgb += c2.rgb * w; sumW += w;\n" +
                "  }\n" +
                "  if (uCamMask.w > 0.5) {\n" +
                "    vec4 c3 = sampleHomographyCam(uH3, worldXY, uQuadMap.w, uCamK1.w, uFlipXCam.w, uFlipYCam.w, w);\n" +
                "    sumRgb += c3.rgb * w; sumW += w;\n" +
                "  }\n" +
                "  vec3 bgCol = vec3(0.06, 0.08, 0.11);\n" +
                "  vec3 rgb = (sumW > 0.001) ? mix(bgCol, sumRgb / sumW, clamp(sumW, 0.0, 1.0)) : bgCol;\n" +
                "  rgb = clamp(rgb * uExposure, 0.0, 1.0);\n" +
                "  if (uFlatCalib < 0.5) {\n" +
                "    float rad = length(vec2(vWorld.x, vWorld.z));\n" +
                "    float vig = 1.0 - smoothstep(6.2, 9.8, rad) * 0.34;\n" +
                "    float under = smoothstep(0.55, 0.92, max(abs(vWorld.x) / 0.85, abs(vWorld.z) / 1.90));\n" +
                "    rgb = mix(rgb * 0.28, rgb * vig, under);\n" +
                "  }\n" +
                "  if (uShowGrid > 0.5) {\n" +
                "    vec2 g = abs(fract(worldXY + 0.5) - 0.5);\n" +
                "    float line = 1.0 - smoothstep(0.012, 0.028, min(g.x, g.y));\n" +
                "    float axis = 1.0 - smoothstep(0.018, 0.040, min(abs(worldXY.x), abs(worldXY.y)));\n" +
                "    rgb = mix(rgb, vec3(0.18, 0.32, 0.45), line * 0.35);\n" +
                "    rgb = mix(rgb, vec3(0.0, 0.83, 1.0), axis * 0.48);\n" +
                "  }\n" +
                "  gl_FragColor = vec4(rgb, 1.0);\n" +
                "}\n";
    }

    // Shared 4-camera Image Stitching GLSL body (parameterized for samplerExternalOES or sampler2D)
    private static String makeStitchFrag(boolean isOes) {
        String ext = isOes ? "#extension GL_OES_EGL_image_external : require\n" : "";
        String sampler = isOes ? "samplerExternalOES" : "sampler2D";
        return ext +
                "precision highp float;\n" +
                "uniform " + sampler + " uTex;\n" +
                "uniform float uFisheyeK1;\n" +
                "uniform float uIpmScale;\n" +
                "uniform float uSeamBlend;\n" +
                "uniform float uExposure;\n" +
                "uniform float uCrop;\n" +
                "uniform float uLayout1x4;\n" + // 1.0 = K4811 1x4 vertical stack (full width u, 4 vertical bands), 0.0 = 2x2 grid
                "uniform float uFlipY;\n" +
                "uniform vec4 uQuadMap;\n" +   // x=frontSlot, y=rearSlot, z=leftSlot, w=rightSlot (0..3)
                "varying vec3 vWorld;\n" +
                "\n" +
                "vec2 mapQuadUv(float qIdx, vec2 localUv) {\n" +
                "  vec2 uvIn = vec2(localUv.x, (uFlipY > 0.5) ? (1.0 - localUv.y) : localUv.y);\n" +
                "  vec2 c = clamp(uvIn, vec2(uCrop), vec2(1.0 - uCrop));\n" +
                "  if (uLayout1x4 > 0.5) {\n" +
                "    return vec2(c.x, (qIdx + c.y) * 0.25);\n" +
                "  }\n" +
                "  float col = mod(qIdx, 2.0);\n" +
                "  float row = floor(qIdx * 0.5);\n" +
                "  return vec2(col * 0.5 + c.x * 0.5, row * 0.5 + c.y * 0.5);\n" +
                "}\n" +
                "\n" +
                "vec2 fisheyeWarp(vec2 p) {\n" +
                "  float r2 = dot(p, p);\n" +
                "  float d = 1.0 + uFisheyeK1 * r2 + (0.28 * uFisheyeK1) * r2 * r2;\n" +
                "  return p / max(0.35, d);\n" +
                "}\n" +
                "\n" +
                "vec4 sampleCam(float qIdx, vec2 planePt) {\n" +
                "  vec2 distorted = fisheyeWarp(planePt);\n" +
                "  vec2 uv = distorted * 0.5 + 0.5;\n" +
                "  vec2 qUv = mapQuadUv(qIdx, uv);\n" +
                "  return texture2D(uTex, qUv);\n" +
                "}\n" +
                "\n" +
                "void main() {\n" +
                "  float x = vWorld.x;\n" +
                "  float y = vWorld.y;\n" +
                "  float z = vWorld.z;\n" +
                "  float scale = max(0.45, uIpmScale);\n" +
                "  float invSpan = 1.0 / (5.2 * scale);\n" +
                "\n" +
                "  // Project world point into each of the 4 automotive camera planes (IPM + bowl wall)\n" +
                "  // Start ground projection slightly past bumper/plate edge (0.72 instead of 0.88) for clean surround view\n" +
                "  float fDist = max(0.30, (-z - 1.35) + y * 1.45);\n" +
                "  vec2 pFront = vec2(x * invSpan * 1.25, 0.72 - (fDist * invSpan * 1.50) - y * 0.16);\n" +
                "\n" +
                "  float rDist = max(0.30, (z - 1.35) + y * 1.45);\n" +
                "  vec2 pRear = vec2(-x * invSpan * 1.25, 0.72 - (rDist * invSpan * 1.50) - y * 0.16);\n" +
                "\n" +
                "  float lDist = max(0.25, (-x - 0.65) + y * 1.45);\n" +
                "  vec2 pLeft = vec2(-z * invSpan * 1.05, 0.72 - (lDist * invSpan * 1.65) - y * 0.16);\n" +
                "\n" +
                "  float riDist = max(0.25, (x - 0.65) + y * 1.45);\n" +
                "  vec2 pRight = vec2(z * invSpan * 1.05, 0.72 - (riDist * invSpan * 1.65) - y * 0.16);\n" +
                "\n" +
                "  // Smooth 4-diagonal Seam Blending weights (Alpha Feathering across +/-45 deg & +/-135 deg)\n" +
                "  // Normalized anisotropic aspect (car is longer along Z than X)\n" +
                "  float ax = abs(x) * 1.38;\n" +
                "  float az = abs(z);\n" +
                "  float diagDiff = (az - ax) / max(0.25, az + ax);\n" +
                "  float bw = max(0.03, uSeamBlend);\n" +
                "  float wFB = smoothstep(-bw, bw, diagDiff);\n" +
                "  float wLR = 1.0 - wFB;\n" +
                "  float wFront = wFB * smoothstep(0.18, -0.18, z);\n" +
                "  float wRear  = wFB * smoothstep(-0.18, 0.18, z);\n" +
                "  float wLeft  = wLR * smoothstep(0.15, -0.15, x);\n" +
                "  float wRight = wLR * smoothstep(-0.15, 0.15, x);\n" +
                "\n" +
                "  vec4 col = vec4(0.0);\n" +
                "  float wSum = 0.0;\n" +
                "  if (wFront > 0.002) { col += sampleCam(uQuadMap.x, pFront) * wFront; wSum += wFront; }\n" +
                "  if (wRear  > 0.002) { col += sampleCam(uQuadMap.y, pRear)  * wRear;  wSum += wRear;  }\n" +
                "  if (wLeft  > 0.002) { col += sampleCam(uQuadMap.z, pLeft)  * wLeft;  wSum += wLeft;  }\n" +
                "  if (wRight > 0.002) { col += sampleCam(uQuadMap.w, pRight) * wRight; wSum += wRight; }\n" +
                "  vec3 rgb = (wSum > 0.001) ? (col.rgb / wSum) : vec3(0.08, 0.10, 0.13);\n" +
                "\n" +
                "  // Exposure equalization + gentle outer horizon vignette\n" +
                "  float rad = length(vec2(x, z));\n" +
                "  float vig = 1.0 - smoothstep(6.2, 9.8, rad) * 0.36;\n" +
                "  rgb = clamp(rgb * uExposure * vig, 0.0, 1.0);\n" +
                "\n" +
                "  // Subtle dark under-chassis blend directly beneath the car body\n" +
                "  float under = smoothstep(0.55, 0.92, max(abs(x) / 0.85, abs(z) / 1.90));\n" +
                "  rgb = mix(rgb * 0.28, rgb, under);\n" +
                "  gl_FragColor = vec4(rgb, 1.0);\n" +
                "}\n";
    }

    // Full-screen single-camera fisheye-undistorted view (used in Front / Rear / Left / Right modes)
    private static final String QUAD_VERT =
            "attribute vec2 aPos;\n" +
            "attribute vec2 aUv;\n" +
            "varying vec2 vUv;\n" +
            "void main() {\n" +
            "  vUv = aUv;\n" +
            "  gl_Position = vec4(aPos, 0.0, 1.0);\n" +
            "}\n";

    private static String makeSingleCamFrag(boolean isOes) {
        String ext = isOes ? "#extension GL_OES_EGL_image_external : require\n" : "";
        String sampler = isOes ? "samplerExternalOES" : "sampler2D";
        return ext +
                "precision highp float;\n" +
                "uniform " + sampler + " uTex;\n" +
                "uniform float uQuadIdx;\n" +  // -1 = full frame, 0..3 = slot
                "uniform float uFisheyeK1;\n" +
                "uniform float uExposure;\n" +
                "uniform float uCrop;\n" +
                "uniform float uLayout1x4;\n" +
                "uniform float uMirrorX;\n" +
                "uniform float uFlipY;\n" +
                "varying vec2 vUv;\n" +
                "void main() {\n" +
                "  vec2 rawUv = vec2((uMirrorX > 0.5) ? (1.0 - vUv.x) : vUv.x, (uFlipY > 0.5) ? (1.0 - vUv.y) : vUv.y);\n" +
                "  vec2 centered = (rawUv - 0.5) * 2.0;\n" +
                "  float r2 = dot(centered, centered);\n" +
                "  float d = 1.0 + (uFisheyeK1 * 0.65) * r2;\n" +
                "  vec2 uv = (centered / max(0.4, d)) * 0.5 + 0.5;\n" +
                "  uv = clamp(uv, vec2(uCrop), vec2(1.0 - uCrop));\n" +
                "  if (uQuadIdx >= 0.0) {\n" +
                "    if (uLayout1x4 > 0.5) {\n" +
                "      uv = vec2(uv.x, (uQuadIdx + uv.y) * 0.25);\n" +
                "    } else {\n" +
                "      float col = mod(uQuadIdx, 2.0);\n" +
                "      float row = floor(uQuadIdx * 0.5);\n" +
                "      uv = vec2(col * 0.5 + uv.x * 0.5, row * 0.5 + uv.y * 0.5);\n" +
                "    }\n" +
                "  }\n" +
                "  vec3 rgb = clamp(texture2D(uTex, uv).rgb * uExposure, 0.0, 1.0);\n" +
                "  gl_FragColor = vec4(rgb, 1.0);\n" +
                "}\n";
    }

    // NV21 (Y + VU interleaved) GPU shader for OEM AMapService live shared-memory stream!
    private static final String YUV_SINGLE_FRAG =
            "precision mediump float;\n" +
            "uniform sampler2D uTexY;\n" +
            "uniform sampler2D uTexUV;\n" +
            "uniform float uFisheyeK1;\n" +
            "uniform float uExposure;\n" +
            "varying vec2 vUv;\n" +
            "void main() {\n" +
            "  vec2 centered = (vUv - 0.5) * 2.0;\n" +
            "  float r2 = dot(centered, centered);\n" +
            "  vec2 uv = (centered / max(0.45, 1.0 + uFisheyeK1 * 0.5 * r2)) * 0.5 + 0.5;\n" +
            "  uv = clamp(uv, vec2(0.01), vec2(0.99));\n" +
            "  float y = texture2D(uTexY, uv).r;\n" +
            "  vec4 uvSample = texture2D(uTexUV, uv);\n" +
            "  float v = uvSample.r - 0.5;\n" + // NV21: V first, then U
            "  float u = uvSample.a - 0.5;\n" +
            "  float r = y + 1.402 * v;\n" +
            "  float g = y - 0.344136 * u - 0.714136 * v;\n" +
            "  float b = y + 1.772 * u;\n" +
            "  gl_FragColor = vec4(clamp(vec3(r, g, b) * uExposure, 0.0, 1.0), 1.0);\n" +
            "}\n";

    // Programs
    private int progBowlOes, progBowl2d;
    private int progQuadBowlOes, progQuadBowl2d;
    private int progCalibPlaneOes, progCalibPlane2d;
    private int progSingleOes, progSingle2d, progSingleYuv;

    // Cached 3x3 column-major Homography matrices for the 4 cameras (F, R, L, Ri)
    private final float[][] homographies = new float[][]{
            {1,0,0, 0,1,0, 0,0,1},
            {1,0,0, 0,1,0, 0,0,1},
            {1,0,0, 0,1,0, 0,0,1},
            {1,0,0, 0,1,0, 0,0,1}
    };

    // Textures
    private int oesTexId = 0;
    private SurfaceTexture oesSurfaceTexture;
    private volatile boolean oesFrameAvailable = false;

    private int demoTexId = 0;
    private int yTexId = 0, uvTexId = 0;
    private final Object yuvLock = new Object();
    private byte[] pendingYuv;
    private int yuvW = 0, yuvH = 0;
    private boolean yuvDirty = false;
    private ByteBuffer yBuf, uvBuf;
    private boolean yuvTexAllocated = false;
    private int allocYuvW = 0, allocYuvH = 0;

    // Geometry
    private FloatBuffer bowlVbo;
    private int bowlVertCount;
    private FloatBuffer quadVbo;

    public static final int OES_LAYOUT_SINGLE = 0;
    public static final int OES_LAYOUT_1X4 = 1;
    public static final int OES_LAYOUT_2X2 = 2;

    private volatile int feedMode = FEED_NONE;
    private volatile int oesAutoLayout = OES_LAYOUT_SINGLE;
    private volatile StitchConfig config = new StitchConfig();

    public void initGl() {
        progBowlOes = buildProgram(BOWL_VERT, makeStitchFrag(true));
        progBowl2d = buildProgram(BOWL_VERT, makeStitchFrag(false));
        progQuadBowlOes = buildProgram(BOWL_VERT, makeQuadHomographyFrag(true));
        progQuadBowl2d = buildProgram(BOWL_VERT, makeQuadHomographyFrag(false));
        progCalibPlaneOes = buildProgram(CALIB_PLANE_VERT, makeQuadHomographyFrag(true));
        progCalibPlane2d = buildProgram(CALIB_PLANE_VERT, makeQuadHomographyFrag(false));
        progSingleOes = buildProgram(QUAD_VERT, makeSingleCamFrag(true));
        progSingle2d = buildProgram(QUAD_VERT, makeSingleCamFrag(false));
        progSingleYuv = buildProgram(QUAD_VERT, YUV_SINGLE_FRAG);

        // External OES texture for zero-copy Camera2 / DVR MediaPlayer
        int[] t = new int[4];
        GLES20.glGenTextures(4, t, 0);
        oesTexId = t[0];
        demoTexId = t[1];
        yTexId = t[2];
        uvTexId = t[3];

        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        oesSurfaceTexture = new SurfaceTexture(oesTexId);
        oesSurfaceTexture.setOnFrameAvailableListener(new SurfaceTexture.OnFrameAvailableListener() {
            @Override public void onFrameAvailable(SurfaceTexture st) {
                oesFrameAvailable = true;
            }
        });

        setup2dTexture(yTexId);
        setup2dTexture(uvTexId);
        setup2dTexture(demoTexId);
        uploadSyntheticFisheyeDemoGrid();

        buildBowlMesh(64, 22);
        buildQuadMesh();
    }

    public SurfaceTexture getOesSurfaceTexture() {
        return oesSurfaceTexture;
    }

    public void setFeedMode(int mode) {
        this.feedMode = mode;
    }

    public int getFeedMode() {
        return feedMode;
    }

    public void setConfig(StitchConfig cfg) {
        if (cfg != null) {
            this.config = cfg;
            recomputeHomographies();
        }
    }

    public void recomputeHomographies() {
        StitchConfig cfg = this.config;
        if (cfg == null) return;
        for (int c = 0; c < 4; c++) {
            float[] h = StitchConfig.computeWorldToUvHomography(cfg.camQuads[c]);
            if (h != null) {
                homographies[c] = h;
            }
        }
    }

    public void setOesAutoLayout(int autoLayout) {
        this.oesAutoLayout = autoLayout;
    }

    /** Returns effective layout: OES_LAYOUT_1X4, OES_LAYOUT_2X2, or OES_LAYOUT_SINGLE. */
    public int getEffectiveLayout() {
        if (feedMode == FEED_DEMO_2X2) return OES_LAYOUT_2X2;
        if (feedMode == FEED_YUV_SINGLE) return OES_LAYOUT_SINGLE;
        if (config.layoutMode == StitchConfig.LAYOUT_1X4_VERT) return OES_LAYOUT_1X4;
        if (config.layoutMode == StitchConfig.LAYOUT_2X2_GRID) return OES_LAYOUT_2X2;
        if (config.layoutMode == StitchConfig.LAYOUT_SINGLE) return OES_LAYOUT_SINGLE;
        return oesAutoLayout;
    }

    public boolean hasStitchedBowl() {
        if (feedMode == FEED_DEMO_2X2) return true;
        if (feedMode == FEED_OES_2X2) {
            return getEffectiveLayout() != OES_LAYOUT_SINGLE;
        }
        return false;
    }

    public void updateYuvFrame(byte[] nv21, int w, int h) {
        if (nv21 == null || w <= 0 || h <= 0) return;
        int need = w * h * 3 / 2;
        if (nv21.length < need) return;
        synchronized (yuvLock) {
            if (pendingYuv == null || pendingYuv.length != need) {
                pendingYuv = new byte[need];
            }
            System.arraycopy(nv21, 0, pendingYuv, 0, need);
            yuvW = w;
            yuvH = h;
            yuvDirty = true;
        }
    }

    public void updateFrameTextures() {
        if (feedMode == FEED_OES_2X2 && oesSurfaceTexture != null && oesFrameAvailable) {
            oesFrameAvailable = false;
            try { oesSurfaceTexture.updateTexImage(); } catch (Exception ignored) {}
        }
        if (feedMode == FEED_YUV_SINGLE && yuvDirty) {
            uploadYuvToGpu();
        }
    }

    public boolean hasAnyLiveFeed() {
        return feedMode != FEED_NONE;
    }

    /** Renders the 3D Stitched Bowl (or flat Bird's-Eye stitched ground) using vpMatrix. */
    public void drawStitchedBowl(float[] vpMatrix, boolean flatTopDown) {
        if (!hasStitchedBowl()) return;
        boolean useOes = (feedMode == FEED_OES_2X2);
        if (config.useQuadHomography) {
            recomputeHomographies();
            int prog = useOes ? progQuadBowlOes : progQuadBowl2d;
            GLES20.glUseProgram(prog);
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uMVP"), 1, false, vpMatrix, 0);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uBowlHeight"), flatTopDown ? 0.08f : config.bowlHeight);
            bindHomographyUniforms(prog, useOes, StitchConfig.MASK_ALL, false, false, false);

            int hPos = GLES20.glGetAttribLocation(prog, "aPos");
            if (hPos >= 0) {
                bowlVbo.position(0);
                GLES20.glEnableVertexAttribArray(hPos);
                GLES20.glVertexAttribPointer(hPos, 3, GLES20.GL_FLOAT, false, 12, bowlVbo);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, bowlVertCount);
                GLES20.glDisableVertexAttribArray(hPos);
            }
            return;
        }

        int prog = useOes ? progBowlOes : progBowl2d;
        GLES20.glUseProgram(prog);

        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uMVP"), 1, false, vpMatrix, 0);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uBowlHeight"), flatTopDown ? 0.08f : config.bowlHeight);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uFisheyeK1"), config.fisheyeK1);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uIpmScale"), config.ipmScale);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uSeamBlend"), config.seamBlend);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uExposure"), config.exposureGain);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uCrop"), config.cropMargin);
        boolean use1x4 = (getEffectiveLayout() == OES_LAYOUT_1X4);
        boolean isDemo = (feedMode == FEED_DEMO_2X2);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uLayout1x4"), use1x4 ? 1f : 0f);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uFlipY"), (!isDemo && config.flipVertical) ? 1f : 0f);
        int[] qm = config.getSlotMap(use1x4, isDemo);
        GLES20.glUniform4f(GLES20.glGetUniformLocation(prog, "uQuadMap"), qm[0], qm[1], qm[2], qm[3]);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        if (useOes) {
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId);
        } else {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, demoTexId);
        }
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uTex"), 0);

        int hPos = GLES20.glGetAttribLocation(prog, "aPos");
        if (hPos >= 0) {
            bowlVbo.position(0);
            GLES20.glEnableVertexAttribArray(hPos);
            GLES20.glVertexAttribPointer(hPos, 3, GLES20.GL_FLOAT, false, 12, bowlVbo);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, bowlVertCount);
            GLES20.glDisableVertexAttribArray(hPos);
        }
    }

    /**
     * Renders the flat 1:1 orthographic Bird's-Eye calibration plane for interactive 4-corner alignment.
     * Supports isolating specific cameras (e.g. Front + Left) and X-ray 50/50 overlap mode!
     */
    public void drawCalibrationPlane(float worldSpanX, float worldSpanY) {
        if (!hasStitchedBowl()) return;
        recomputeHomographies();
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        boolean useOes = (feedMode == FEED_OES_2X2);
        int prog = useOes ? progCalibPlaneOes : progCalibPlane2d;
        GLES20.glUseProgram(prog);
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "uWorldSpan"), worldSpanX, worldSpanY);
        bindHomographyUniforms(prog, useOes, config.calibCamMask, config.calibXrayBlend, config.calibShowGrid, true);

        int hPos = GLES20.glGetAttribLocation(prog, "aPos");
        if (hPos >= 0) {
            quadVbo.position(0);
            GLES20.glEnableVertexAttribArray(hPos);
            GLES20.glVertexAttribPointer(hPos, 2, GLES20.GL_FLOAT, false, 16, quadVbo);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            GLES20.glDisableVertexAttribArray(hPos);
        }
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
    }

    private void bindHomographyUniforms(int prog, boolean useOes, int mask, boolean xray, boolean showGrid, boolean flatCalib) {
        GLES20.glUniformMatrix3fv(GLES20.glGetUniformLocation(prog, "uH0"), 1, false, homographies[0], 0);
        GLES20.glUniformMatrix3fv(GLES20.glGetUniformLocation(prog, "uH1"), 1, false, homographies[1], 0);
        GLES20.glUniformMatrix3fv(GLES20.glGetUniformLocation(prog, "uH2"), 1, false, homographies[2], 0);
        GLES20.glUniformMatrix3fv(GLES20.glGetUniformLocation(prog, "uH3"), 1, false, homographies[3], 0);

        GLES20.glUniform4f(GLES20.glGetUniformLocation(prog, "uCamMask"),
                (mask & StitchConfig.MASK_FRONT) != 0 ? 1f : 0f,
                (mask & StitchConfig.MASK_REAR)  != 0 ? 1f : 0f,
                (mask & StitchConfig.MASK_LEFT)  != 0 ? 1f : 0f,
                (mask & StitchConfig.MASK_RIGHT) != 0 ? 1f : 0f);

        GLES20.glUniform4f(GLES20.glGetUniformLocation(prog, "uCamK1"),
                config.camFisheyeK1[0], config.camFisheyeK1[1], config.camFisheyeK1[2], config.camFisheyeK1[3]);
        GLES20.glUniform4f(GLES20.glGetUniformLocation(prog, "uFlipXCam"),
                config.camFlipX[0] ? 1f : 0f, config.camFlipX[1] ? 1f : 0f,
                config.camFlipX[2] ? 1f : 0f, config.camFlipX[3] ? 1f : 0f);
        GLES20.glUniform4f(GLES20.glGetUniformLocation(prog, "uFlipYCam"),
                config.camFlipY[0] ? 1f : 0f, config.camFlipY[1] ? 1f : 0f,
                config.camFlipY[2] ? 1f : 0f, config.camFlipY[3] ? 1f : 0f);

        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uSeamBlend"), config.seamBlend);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uExposure"), config.exposureGain);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uCrop"), config.cropMargin);

        boolean use1x4 = (getEffectiveLayout() == OES_LAYOUT_1X4);
        boolean isDemo = (feedMode == FEED_DEMO_2X2);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uLayout1x4"), use1x4 ? 1f : 0f);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uFlipY"), (!isDemo && config.flipVertical) ? 1f : 0f);
        int[] qm = config.getSlotMap(use1x4, isDemo);
        GLES20.glUniform4f(GLES20.glGetUniformLocation(prog, "uQuadMap"), qm[0], qm[1], qm[2], qm[3]);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uXrayMode"), xray ? 1f : 0f);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uShowGrid"), showGrid ? 1f : 0f);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uFlatCalib"), flatCalib ? 1f : 0f);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        if (useOes) {
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId);
        } else {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, demoTexId);
        }
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uTex"), 0);
    }

    /**
     * Renders a full-viewport fisheye-undistorted live camera view on the right panel.
     * direction: 0=Front, 1=Rear, 2=Left, 3=Right
     */
    public void drawSingleCameraBackdrop(int direction) {
        if (feedMode == FEED_NONE) return;
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);

        if (feedMode == FEED_YUV_SINGLE) {
            if (!yuvTexAllocated) {
                GLES20.glEnable(GLES20.GL_DEPTH_TEST);
                return;
            }
            GLES20.glUseProgram(progSingleYuv);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, yTexId);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(progSingleYuv, "uTexY"), 0);

            GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, uvTexId);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(progSingleYuv, "uTexUV"), 1);

            GLES20.glUniform1f(GLES20.glGetUniformLocation(progSingleYuv, "uFisheyeK1"), config.fisheyeK1);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(progSingleYuv, "uExposure"), config.exposureGain);
            drawFullscreenQuad(progSingleYuv);
        } else {
            boolean useOes = (feedMode == FEED_OES_2X2);
            int effLayout = getEffectiveLayout();
            boolean use1x4 = (effLayout == OES_LAYOUT_1X4);
            boolean isSingle = (effLayout == OES_LAYOUT_SINGLE);
            boolean isDemo = (feedMode == FEED_DEMO_2X2);
            int prog = useOes ? progSingleOes : progSingle2d;
            GLES20.glUseProgram(prog);
            int[] qm = config.getSlotMap(use1x4, isDemo);
            int dirIdx = Math.max(0, Math.min(3, direction));
            float qIdx = isSingle ? -1.0f : (float) qm[dirIdx];

            GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uQuadIdx"), qIdx);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uFisheyeK1"), config.fisheyeK1);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uExposure"), config.exposureGain);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uCrop"), config.cropMargin);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uLayout1x4"), use1x4 ? 1f : 0f);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uMirrorX"), (dirIdx == 1 && config.mirrorRear) ? 1f : 0f);
            GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uFlipY"), (!isDemo && config.flipVertical) ? 1f : 0f);

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            if (useOes) {
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId);
            } else {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, demoTexId);
            }
            GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uTex"), 0);
            drawFullscreenQuad(prog);
        }

        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
    }

    private void drawFullscreenQuad(int prog) {
        int hPos = GLES20.glGetAttribLocation(prog, "aPos");
        int hUv = GLES20.glGetAttribLocation(prog, "aUv");
        if (hPos < 0 || hUv < 0) return;
        quadVbo.position(0);
        GLES20.glEnableVertexAttribArray(hPos);
        GLES20.glVertexAttribPointer(hPos, 2, GLES20.GL_FLOAT, false, 16, quadVbo);
        quadVbo.position(2);
        GLES20.glEnableVertexAttribArray(hUv);
        GLES20.glVertexAttribPointer(hUv, 2, GLES20.GL_FLOAT, false, 16, quadVbo);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(hPos);
        GLES20.glDisableVertexAttribArray(hUv);
    }

    private void uploadYuvToGpu() {
        byte[] copy;
        int w, h;
        synchronized (yuvLock) {
            if (!yuvDirty || pendingYuv == null) return;
            copy = pendingYuv;
            w = yuvW;
            h = yuvH;
            yuvDirty = false;
        }
        int yLen = w * h;
        int uvLen = yLen / 2;
        if (yBuf == null || yBuf.capacity() != yLen) {
            yBuf = ByteBuffer.allocateDirect(yLen).order(ByteOrder.nativeOrder());
        }
        if (uvBuf == null || uvBuf.capacity() != uvLen) {
            uvBuf = ByteBuffer.allocateDirect(uvLen).order(ByteOrder.nativeOrder());
        }
        yBuf.position(0);
        yBuf.put(copy, 0, yLen);
        yBuf.position(0);

        uvBuf.position(0);
        uvBuf.put(copy, yLen, uvLen);
        uvBuf.position(0);

        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, yTexId);
        if (!yuvTexAllocated || allocYuvW != w || allocYuvH != h) {
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE, w, h, 0,
                    GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, yBuf);
        } else {
            GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, w, h,
                    GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, yBuf);
        }

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, uvTexId);
        if (!yuvTexAllocated || allocYuvW != w || allocYuvH != h) {
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE_ALPHA, w / 2, h / 2, 0,
                    GLES20.GL_LUMINANCE_ALPHA, GLES20.GL_UNSIGNED_BYTE, uvBuf);
            yuvTexAllocated = true;
            allocYuvW = w;
            allocYuvH = h;
        } else {
            GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, w / 2, h / 2,
                    GLES20.GL_LUMINANCE_ALPHA, GLES20.GL_UNSIGNED_BYTE, uvBuf);
        }
    }

    /**
     * Generates a rich, realistic 1024x576 2x2 synthetic 4-camera parking-lot texture
     * (Front=TL, Rear=TR, Left=BL, Right=BR) with interlocking bricks, yellow crosswalk hatch,
     * white stall lines, curb, greenery & horizon sky so users can preview & tune the real
     * GPU Image Stitching + 3D Bowl shader even on the desktop emulator!
     */
    private void uploadSyntheticFisheyeDemoGrid() {
        int W = 1024, H = 576;
        int qw = W / 2, qh = H / 2;
        Bitmap bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(Color.parseColor("#1A1E24"));

        drawDemoQuadrant(c, 0, 0, qw, qh, "FRENTE", Color.parseColor("#4D5B6B"), Color.parseColor("#6E5D4F"), true, false);
        drawDemoQuadrant(c, qw, 0, qw, qh, "TRASEIRA", Color.parseColor("#546170"), Color.parseColor("#736153"), false, false);
        drawDemoQuadrant(c, 0, qh, qw, qh, "ESQUERDA", Color.parseColor("#465363"), Color.parseColor("#595A5E"), false, true);
        drawDemoQuadrant(c, qw, qh, qw, qh, "DIREITA", Color.parseColor("#4C5868"), Color.parseColor("#655A4A"), true, true);

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, demoTexId);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0);
        bmp.recycle();
    }

    private void drawDemoQuadrant(Canvas c, int ox, int oy, int w, int h, String label,
                                  int wallCol, int paverCol, boolean yellowZone, boolean sideView) {
        c.save();
        c.clipRect(ox, oy, ox + w, oy + h);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // Upper wall / building / trees (mapped onto curved 3D Bowl wall!)
        p.setShader(new LinearGradient(ox, oy, ox, oy + h * 0.44f,
                Color.parseColor("#2A4866"), wallCol, Shader.TileMode.CLAMP));
        c.drawRect(ox, oy, ox + w, oy + h * 0.44f, p);
        p.setShader(null);

        // Building / garage facade details on bowl horizon
        p.setColor(Color.parseColor("#354252"));
        c.drawRect(ox + w * 0.08f, oy + h * 0.14f, ox + w * 0.42f, oy + h * 0.42f, p);
        p.setColor(Color.parseColor("#22382B"));
        c.drawCircle(ox + w * 0.72f, oy + h * 0.24f, h * 0.16f, p);
        c.drawCircle(ox + w * 0.86f, oy + h * 0.27f, h * 0.14f, p);

        // Ground paving (warm interlocking pavers like a real driveway/garage!)
        p.setShader(new LinearGradient(ox, oy + h * 0.42f, ox, oy + h,
                paverCol, Color.parseColor("#463E38"), Shader.TileMode.CLAMP));
        c.drawRect(ox, oy + h * 0.42f, ox + w, oy + h, p);
        p.setShader(null);

        // Brick/paver grid lines for crisp visual feedback while adjusting Fisheye k1 & IPM Scale!
        p.setColor(Color.argb(65, 22, 18, 15));
        p.setStrokeWidth(2f);
        for (int row = 0; row < 10; row++) {
            float y = oy + h * (0.44f + row * 0.056f);
            c.drawLine(ox, y, ox + w, y, p);
        }
        for (int col = 0; col <= 12; col++) {
            float x = ox + w * (col / 12f);
            c.drawLine(x, oy + h * 0.44f, x, oy + h, p);
        }

        // Crisp white parking stall line
        p.setColor(Color.argb(215, 240, 244, 248));
        p.setStrokeWidth(6f);
        if (sideView) {
            c.drawLine(ox + w * 0.05f, oy + h * 0.74f, ox + w * 0.95f, oy + h * 0.74f, p);
        } else {
            c.drawLine(ox + w * 0.16f, oy + h * 0.48f, ox + w * 0.10f, oy + h * 0.98f, p);
            c.drawLine(ox + w * 0.84f, oy + h * 0.48f, ox + w * 0.90f, oy + h * 0.98f, p);
        }

        // Yellow safety crosshatch stripe (visually proves seam stitching alignment!)
        if (yellowZone) {
            p.setColor(Color.argb(190, 242, 198, 45));
            p.setStrokeWidth(5f);
            float yTop = oy + h * 0.56f;
            float yBot = oy + h * 0.70f;
            c.drawLine(ox + w * 0.56f, yTop, ox + w * 0.94f, yTop, p);
            c.drawLine(ox + w * 0.56f, yBot, ox + w * 0.94f, yBot, p);
            for (int k = 0; k < 5; k++) {
                float sx = ox + w * (0.58f + k * 0.075f);
                c.drawLine(sx, yTop, sx + w * 0.05f, yBot, p);
            }
        }

        // Subtle camera orientation badge near bottom corner
        p.setColor(Color.argb(160, 0, 212, 255));
        p.setTextSize(15f);
        p.setFakeBoldText(true);
        c.drawText("CAM " + label, ox + 14, oy + 24, p);
        c.restore();
    }

    /** Builds a 3D Bowl mesh: flat ground r in [0..3.6], rising parabolically for r in [3.6..9.6]. */
    private void buildBowlMesh(int slices, int rings) {
        List<Float> verts = new ArrayList<Float>();
        float maxR = 9.6f;
        float flatR = 3.5f;

        for (int r = 0; r < rings; r++) {
            float r0 = (r / (float) rings) * maxR;
            float r1 = ((r + 1) / (float) rings) * maxR;
            float y0 = bowlY(r0, flatR, maxR);
            float y1 = bowlY(r1, flatR, maxR);

            for (int s = 0; s < slices; s++) {
                double a0 = 2.0 * Math.PI * s / slices;
                double a1 = 2.0 * Math.PI * (s + 1) / slices;
                float c0 = (float) Math.cos(a0), s0 = (float) Math.sin(a0);
                float c1 = (float) Math.cos(a1), s1 = (float) Math.sin(a1);

                // Slightly elongated along Z to match car proportions
                float x00 = c0 * r0 * 0.92f, z00 = s0 * r0 * 1.12f;
                float x10 = c1 * r0 * 0.92f, z10 = s1 * r0 * 1.12f;
                float x01 = c0 * r1 * 0.92f, z01 = s0 * r1 * 1.12f;
                float x11 = c1 * r1 * 0.92f, z11 = s1 * r1 * 1.12f;

                addPos(verts, x00, y0, z00);
                addPos(verts, x01, y1, z01);
                addPos(verts, x11, y1, z11);

                addPos(verts, x00, y0, z00);
                addPos(verts, x11, y1, z11);
                addPos(verts, x10, y0, z10);
            }
        }
        bowlVertCount = verts.size() / 3;
        float[] arr = new float[verts.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = verts.get(i);
        bowlVbo = ByteBuffer.allocateDirect(arr.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        bowlVbo.put(arr).position(0);
    }

    private static float bowlY(float r, float flatR, float maxR) {
        if (r <= flatR) return -0.005f;
        float t = (r - flatR) / (maxR - flatR);
        return -0.005f + (float) Math.pow(t, 2.0) * 3.1f;
    }

    private static void addPos(List<Float> list, float x, float y, float z) {
        list.add(x); list.add(y); list.add(z);
    }

    private void buildQuadMesh() {
        float[] q = new float[]{
                -1f, -1f, 0f, 1f,
                 1f, -1f, 1f, 1f,
                -1f,  1f, 0f, 0f,
                 1f,  1f, 1f, 0f
        };
        quadVbo = ByteBuffer.allocateDirect(q.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        quadVbo.put(q).position(0);
    }

    private static void setup2dTexture(int texId) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
    }

    private static int buildProgram(String vs, String fs) {
        int v = GLES20.glCreateShader(GLES20.GL_VERTEX_SHADER);
        GLES20.glShaderSource(v, vs);
        GLES20.glCompileShader(v);
        int f = GLES20.glCreateShader(GLES20.GL_FRAGMENT_SHADER);
        GLES20.glShaderSource(f, fs);
        GLES20.glCompileShader(f);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, v);
        GLES20.glAttachShader(p, f);
        GLES20.glLinkProgram(p);
        return p;
    }
}
