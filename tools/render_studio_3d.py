import math
import os
import tempfile
import bpy
import bmesh
from mathutils import Vector, Euler

# Intermediate PNGs are for review. Only selected WebP assets belong in res/.
OUT_DIR = os.path.abspath("app/build/studio-renders")
os.makedirs(OUT_DIR, exist_ok=True)


def clear_scene():
    bpy.ops.wm.read_factory_settings(use_empty=True)


def setup_cycles(samples=48, transparent=True, raw_color=False):
    scene = bpy.context.scene
    scene.render.engine = "CYCLES"
    scene.cycles.device = "CPU"
    scene.cycles.samples = samples
    scene.cycles.use_denoising = True
    scene.cycles.max_bounces = 8
    scene.cycles.diffuse_bounces = 3
    scene.cycles.glossy_bounces = 4
    scene.cycles.transmission_bounces = 8
    scene.cycles.transparent_max_bounces = 8
    scene.render.film_transparent = transparent
    scene.render.image_settings.file_format = "PNG"
    scene.render.image_settings.color_mode = "RGBA" if transparent else "RGB"
    scene.render.image_settings.color_depth = "8"
    if raw_color:
        scene.view_settings.view_transform = "Raw"
        scene.view_settings.look = "None"
        scene.view_settings.exposure = 0.0
    else:
        try:
            scene.view_settings.view_transform = "AgX"
            scene.view_settings.look = "AgX - Medium High Contrast"
        except Exception:
            scene.view_settings.view_transform = "Filmic"
            scene.view_settings.look = "None"
        scene.view_settings.exposure = 0.20


def add_perspective_camera(location, target=(0, 0, 0), lens_mm=58.0):
    cam_data = bpy.data.cameras.new("StudioCam")
    cam_data.type = "PERSP"
    cam_data.lens = lens_mm
    cam_data.clip_start = 0.05
    cam_data.clip_end = 50.0
    cam = bpy.data.objects.new("StudioCam", cam_data)
    bpy.context.collection.objects.link(cam)
    cam.location = location
    direction = Vector(target) - Vector(location)
    cam.rotation_euler = direction.to_track_quat("-Z", "Y").to_euler()
    bpy.context.scene.camera = cam
    return cam


def add_area_light(name, location, target, energy, size, color=(1.0, 1.0, 1.0), size_y=None):
    ldata = bpy.data.lights.new(name=name, type="AREA")
    ldata.energy = energy
    if size_y is not None:
        ldata.shape = "RECTANGLE"
        ldata.size = size
        ldata.size_y = size_y
    else:
        ldata.size = size
    ldata.color = color
    lobj = bpy.data.objects.new(name, ldata)
    bpy.context.collection.objects.link(lobj)
    lobj.location = location
    direction = Vector(target) - Vector(location)
    lobj.rotation_euler = direction.to_track_quat("-Z", "Y").to_euler()
    return lobj


def setup_studio_world(strength=0.45, color=(0.14, 0.14, 0.15, 1.0)):
    world = bpy.data.worlds.new("StudioWorld")
    bpy.context.scene.world = world
    world.use_nodes = True
    nt = world.node_tree
    nt.nodes.clear()
    bg = nt.nodes.new("ShaderNodeBackground")
    bg.inputs["Color"].default_value = color
    bg.inputs["Strength"].default_value = strength
    out = nt.nodes.new("ShaderNodeOutputWorld")
    nt.links.new(bg.outputs["Background"], out.inputs["Surface"])


def add_shadow_catcher(z=0.0, size=12.0):
    bpy.ops.mesh.primitive_plane_add(size=size, location=(0, 0, z))
    plane = bpy.context.active_object
    plane.is_shadow_catcher = True
    return plane


def set_bsdf(bsdf, name, value):
    if name in bsdf.inputs:
        bsdf.inputs[name].default_value = value


def make_metal_mat(name, base_color, metallic=0.92, roughness=0.25, bump_strength=0.04,
                   radial_grooves=False, vertical_knurl=False, knurl_count=72):
    mat = bpy.data.materials.new(name)
    mat.use_nodes = True
    nt = mat.node_tree
    nt.nodes.clear()
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
    set_bsdf(bsdf, "Base Color", (*base_color, 1.0))
    set_bsdf(bsdf, "Metallic", metallic)
    set_bsdf(bsdf, "Roughness", roughness)
    set_bsdf(bsdf, "Specular IOR Level", 0.58)
    set_bsdf(bsdf, "Coat Weight", 0.08)
    set_bsdf(bsdf, "Coat Roughness", 0.22)

    tc = nt.nodes.new("ShaderNodeTexCoord")
    bump = nt.nodes.new("ShaderNodeBump")
    bump.inputs["Strength"].default_value = bump_strength
    bump.inputs["Distance"].default_value = 0.004

    if radial_grooves:
        sep = nt.nodes.new("ShaderNodeSeparateXYZ")
        nt.links.new(tc.outputs["Object"], sep.inputs["Vector"])
        comb = nt.nodes.new("ShaderNodeCombineXYZ")
        nt.links.new(sep.outputs["X"], comb.inputs["X"])
        nt.links.new(sep.outputs["Y"], comb.inputs["Y"])
        vlen = nt.nodes.new("ShaderNodeVectorMath")
        vlen.operation = "LENGTH"
        nt.links.new(comb.outputs["Vector"], vlen.inputs[0])

        wave = nt.nodes.new("ShaderNodeTexWave")
        wave.wave_type = "BANDS"
        wave.bands_direction = "X"
        wave.inputs["Scale"].default_value = 28.0
        wave.inputs["Distortion"].default_value = 0.08
        comb_r = nt.nodes.new("ShaderNodeCombineXYZ")
        nt.links.new(vlen.outputs["Value"], comb_r.inputs["X"])
        nt.links.new(comb_r.outputs["Vector"], wave.inputs["Vector"])
        nt.links.new(wave.outputs["Fac"], bump.inputs["Height"])
    elif vertical_knurl:
        sep = nt.nodes.new("ShaderNodeSeparateXYZ")
        nt.links.new(tc.outputs["Object"], sep.inputs["Vector"])
        atan = nt.nodes.new("ShaderNodeMath")
        atan.operation = "ARCTAN2"
        nt.links.new(sep.outputs["Y"], atan.inputs[0])
        nt.links.new(sep.outputs["X"], atan.inputs[1])
        mul = nt.nodes.new("ShaderNodeMath")
        mul.operation = "MULTIPLY"
        mul.inputs[1].default_value = float(knurl_count)
        nt.links.new(atan.outputs["Value"], mul.inputs[0])
        sin_n = nt.nodes.new("ShaderNodeMath")
        sin_n.operation = "SINE"
        nt.links.new(mul.outputs["Value"], sin_n.inputs[0])
        nt.links.new(sin_n.outputs["Value"], bump.inputs["Height"])
    else:
        noise = nt.nodes.new("ShaderNodeTexNoise")
        noise.inputs["Scale"].default_value = 150.0
        noise.inputs["Detail"].default_value = 7.0
        nt.links.new(tc.outputs["Object"], noise.inputs["Vector"])
        nt.links.new(noise.outputs["Fac"], bump.inputs["Height"])

    nt.links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])
    nt.links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])
    return mat


def add_lathe(name, profile_rz, segments=160, knurl_amp=0.0, knurl_teeth=64, knurl_z_min=-99, knurl_z_max=99):
    mesh = bpy.data.meshes.new(name)
    obj = bpy.data.objects.new(name, mesh)
    bpy.context.collection.objects.link(obj)
    bm = bmesh.new()
    rings = []
    for r, z in profile_rz:
        if r <= 1e-5:
            rings.append([bm.verts.new((0.0, 0.0, z))])
        else:
            ring = []
            for i in range(segments):
                a = 2.0 * math.pi * i / segments
                dr = 0.0
                if knurl_amp > 0.0 and knurl_z_min <= z <= knurl_z_max:
                    dr = knurl_amp * math.sin(knurl_teeth * a)
                rr = r + dr
                ring.append(bm.verts.new((rr * math.cos(a), rr * math.sin(a), z)))
            rings.append(ring)

    for idx in range(len(rings) - 1):
        a, b = rings[idx], rings[idx + 1]
        if len(a) == 1 and len(b) > 1:
            c = a[0]
            for i in range(segments):
                bm.faces.new((c, b[i], b[(i + 1) % segments]))
        elif len(b) == 1 and len(a) > 1:
            c = b[0]
            for i in range(segments):
                bm.faces.new((a[(i + 1) % segments], a[i], c))
        elif len(a) > 1 and len(b) > 1:
            for i in range(segments):
                ni = (i + 1) % segments
                bm.faces.new((a[i], b[i], b[ni], a[ni]))

    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    bm.to_mesh(mesh)
    bm.free()
    for p in mesh.polygons:
        p.use_smooth = True
    return obj


def make_camera_normal_mat():
    mat = bpy.data.materials.new("CamNormalMat")
    mat.use_nodes = True
    nt = mat.node_tree
    nt.nodes.clear()
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    geom = nt.nodes.new("ShaderNodeNewGeometry")
    vtrans = nt.nodes.new("ShaderNodeVectorTransform")
    vtrans.vector_type = "NORMAL"
    vtrans.convert_from = "WORLD"
    vtrans.convert_to = "CAMERA"
    mul = nt.nodes.new("ShaderNodeVectorMath")
    mul.operation = "MULTIPLY"
    mul.inputs[1].default_value = (0.5, 0.5, 0.5)
    add = nt.nodes.new("ShaderNodeVectorMath")
    add.operation = "ADD"
    add.inputs[1].default_value = (0.5, 0.5, 0.5)
    emit = nt.nodes.new("ShaderNodeEmission")
    emit.inputs["Strength"].default_value = 1.0
    nt.links.new(geom.outputs["Normal"], vtrans.inputs["Vector"])
    nt.links.new(vtrans.outputs["Vector"], mul.inputs[0])
    nt.links.new(mul.outputs["Vector"], add.inputs[0])
    nt.links.new(add.outputs["Vector"], emit.inputs["Color"])
    nt.links.new(emit.outputs["Emission"], out.inputs["Surface"])
    return mat


def render_shutter_3d_sequence():
    def build_scene(press_t):
        clear_scene()
        setup_cycles(samples=48, transparent=True, raw_color=False)
        setup_studio_world(strength=0.42, color=(0.15, 0.145, 0.14, 1.0))
        # 21-degree perspective elevation: shows real tall knurled cylinder side wall & cavity depth
        add_perspective_camera(location=(0.0, -1.78, 4.35), target=(0.0, -0.06, 0.10), lens_mm=54.0)
        add_shadow_catcher(z=0.0, size=10.0)

        add_area_light("Key", (-2.2, 1.8, 3.6), (0, 0, 0.2), energy=220, size=2.6, color=(1.0, 0.95, 0.88))
        add_area_light("RimRight", (2.6, -1.6, 2.2), (0, 0, 0.2), energy=135, size=2.0, color=(0.86, 0.91, 1.0))
        add_area_light("FrontBounce", (0.0, -2.8, 1.6), (0, 0, 0.15), energy=55, size=3.0, color=(0.98, 0.95, 0.90))

        # Tall machined brushed titanium outer collar with physical 3D knurling on exterior wall
        collar_profile = [
            (0.00, 0.00),
            (0.95, 0.00),
            (0.98, 0.03),
            (0.98, 0.25),
            (0.94, 0.30),
            (0.81, 0.30),
            (0.76, 0.26),
            (0.74, 0.06),
            (0.00, 0.06),
        ]
        collar = add_lathe("Collar3D", collar_profile, segments=256,
                           knurl_amp=0.012, knurl_teeth=64, knurl_z_min=0.02, knurl_z_max=0.26)
        collar_mat = make_metal_mat("BrushedTitanium", (0.48, 0.46, 0.44), metallic=0.92, roughness=0.24, bump_strength=0.03)
        collar.data.materials.append(collar_mat)

        # Dark anodized shadow recess ring inside collar
        well_ring = add_lathe("ShadowWell", [
            (0.68, 0.06), (0.755, 0.06), (0.755, 0.255), (0.71, 0.255), (0.71, 0.08), (0.68, 0.08)
        ], segments=128)
        well_mat = make_metal_mat("ObsidianCavity", (0.04, 0.04, 0.042), metallic=0.75, roughness=0.38, bump_strength=0.02)
        well_ring.data.materials.append(well_mat)

        # Plunging Hasselblad international amber-orange metallic shutter button
        z_drop = -0.145 * press_t
        btn_profile = [
            (0.00, 0.275 + z_drop),
            (0.20, 0.278 + z_drop),
            (0.42, 0.288 + z_drop),
            (0.60, 0.304 + z_drop),
            (0.685, 0.314 + z_drop),
            (0.708, 0.298 + z_drop),
            (0.708, 0.070 + z_drop),
            (0.00, 0.070 + z_drop),
        ]
        btn = add_lathe("Plunger3D", btn_profile, segments=160)
        btn_mat = make_metal_mat(
            "HasselbladOrangeBronze",
            base_color=(0.86, 0.39, 0.11),
            metallic=0.88,
            roughness=0.21,
            bump_strength=0.065,
            radial_grooves=True,
        )
        btn.data.materials.append(btn_mat)
        return collar, well_ring, btn

    for i in range(6):
        press_t = i / 5.0
        build_scene(press_t)
        bpy.context.scene.render.resolution_x = 256
        bpy.context.scene.render.resolution_y = 256
        bpy.context.scene.render.filepath = os.path.join(OUT_DIR, f"th_shutter3d_{i}.png")
        bpy.ops.render.render(write_still=True)

    # Normal pass for Frame 0 (in camera space)
    build_scene(0.0)
    for obj in list(bpy.data.objects):
        if obj.type == "MESH":
            if obj.is_shadow_catcher:
                obj.hide_render = True
            else:
                obj.data.materials.clear()
                obj.data.materials.append(make_camera_normal_mat())

    # Background plane facing camera directly so outside pixels = (0.5, 0.5, 1.0)
    cam = bpy.context.scene.camera
    bpy.ops.mesh.primitive_plane_add(size=12.0, location=(0, 0, -0.5))
    bg = bpy.context.active_object
    bg.rotation_euler = cam.rotation_euler
    bg.data.materials.append(make_camera_normal_mat())
    setup_cycles(samples=16, transparent=False, raw_color=True)
    bpy.context.scene.render.resolution_x = 256
    bpy.context.scene.render.resolution_y = 256
    bpy.context.scene.render.filepath = os.path.join(OUT_DIR, "th_shutter3d_normal.png")
    bpy.ops.render.render(write_still=True)


def render_drum_sprite_sheet():
    frame_w, frame_h, frames = 512, 80, 8
    teeth = 44
    tmp_files = []

    for f in range(frames):
        clear_scene()
        setup_cycles(samples=40, transparent=True, raw_color=False)
        setup_studio_world(strength=0.45, color=(0.14, 0.14, 0.15, 1.0))
        add_perspective_camera(location=(0.0, -1.55, 3.65), target=(0.0, 0.0, 0.0), lens_mm=56.0)
        add_shadow_catcher(z=-0.34, size=12.0)

        add_area_light("StripTop", (0.0, 1.6, 3.2), (0, 0, 0), energy=260, size=6.5, size_y=1.1, color=(1.0, 0.96, 0.90))
        add_area_light("StripFront", (0.0, -2.5, 1.2), (0, 0, 0), energy=75, size=6.0, size_y=0.9, color=(0.84, 0.89, 1.0))

        # Horizontal machined knurled barrel rotating around X axis
        # Built along Z in lathe then rotated 90 deg around Y!
        rot_angle = (2.0 * math.pi / teeth) * (f / float(frames))
        mesh = bpy.data.meshes.new("LensDrum")
        obj = bpy.data.objects.new("LensDrum", mesh)
        bpy.context.collection.objects.link(obj)

        bm = bmesh.new()
        segs = 320
        # Build cylinder along X directly from x=-1.45 to x=+1.45
        x_steps = [
            (-1.46, 0.255, False),
            (-1.42, 0.295, False),
            (-1.35, 0.295, True),
            (-0.92, 0.295, True),
            (-0.88, 0.282, False),
            (0.88, 0.282, False),
            (0.92, 0.295, True),
            (1.35, 0.295, True),
            (1.42, 0.295, False),
            (1.46, 0.255, False),
        ]
        rings = []
        # Left cap center
        left_c = bm.verts.new((-1.46, 0.0, 0.0))
        for x, r, knurl in x_steps:
            ring = []
            for i in range(segs):
                a = 2.0 * math.pi * i / segs + rot_angle
                rr = r + (0.012 * math.sin(teeth * (2.0 * math.pi * i / segs)) if knurl else 0.0)
                ring.append(bm.verts.new((x, rr * math.cos(a), rr * math.sin(a))))
            rings.append(ring)
        right_c = bm.verts.new((1.46, 0.0, 0.0))

        for i in range(segs):
            bm.faces.new((left_c, rings[0][(i + 1) % segs], rings[0][i]))
        for k in range(len(rings) - 1):
            a, b = rings[k], rings[k + 1]
            for i in range(segs):
                ni = (i + 1) % segs
                bm.faces.new((a[i], b[i], b[ni], a[ni]))
        for i in range(segs):
            bm.faces.new((rings[-1][i], rings[-1][(i + 1) % segs], right_c))

        bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
        bm.to_mesh(mesh)
        bm.free()
        for p in mesh.polygons:
            p.use_smooth = True

        mat = make_metal_mat("DrumMetal", (0.11, 0.105, 0.10), metallic=0.90, roughness=0.28, bump_strength=0.03)
        obj.data.materials.append(mat)

        bpy.context.scene.render.resolution_x = frame_w
        bpy.context.scene.render.resolution_y = frame_h
        p = os.path.join(tempfile.gettempdir(), f"th_drum_f{f}.png")
        bpy.context.scene.render.filepath = p
        bpy.ops.render.render(write_still=True)
        tmp_files.append(p)

    # Stitch 8 frames vertically into a single 512x640 sprite sheet
    clear_scene()
    sheet = bpy.data.images.new("DrumSheet", width=frame_w, height=frame_h * frames, alpha=True)
    buf = [0.0] * (frame_w * frame_h * frames * 4)
    row_floats = frame_w * 4
    for idx, path in enumerate(tmp_files):
        img = bpy.data.images.load(path)
        px = list(img.pixels)
        # Place frame idx at top-down order: Blender image y=0 is bottom, so idx=0 goes at top!
        y_base = (frames - 1 - idx) * frame_h
        for y in range(frame_h):
            src_off = y * row_floats
            dst_off = (y_base + y) * row_floats
            buf[dst_off:dst_off + row_floats] = px[src_off:src_off + row_floats]
        bpy.data.images.remove(img)
        os.remove(path)

    sheet.pixels.foreach_set(buf)
    sheet.filepath_raw = os.path.join(OUT_DIR, "th_drum_sheet.png")
    sheet.file_format = "PNG"
    sheet.save()


def render_filter_lenses_3d():
    specs = [
        ("th_lens3d_original.png", (0.85, 0.96, 0.94), (0.30, 0.90, 0.80), 0.90, 0.03, (0.04, 0.09, 0.085)),
        ("th_lens3d_master.png",   (0.98, 0.62, 0.18), (1.00, 0.65, 0.15), 0.85, 0.04, (0.14, 0.07, 0.015)),
        ("th_lens3d_soft.png",     (0.98, 0.93, 0.86), (0.98, 0.90, 0.82), 0.64, 0.22, (0.15, 0.13, 0.11)),
        ("th_lens3d_detail.png",   (0.48, 0.70, 0.98), (0.38, 0.66, 1.00), 0.84, 0.04, (0.03, 0.06, 0.12)),
        ("th_lens3d_mono.png",     (0.22, 0.22, 0.24), (0.70, 0.72, 0.76), 0.65, 0.05, (0.02, 0.02, 0.025)),
    ]
    for filename, glass_col, coat_col, trans, rough, back_col in specs:
        clear_scene()
        setup_cycles(samples=52, transparent=True, raw_color=False)
        setup_studio_world(strength=0.45, color=(0.14, 0.14, 0.15, 1.0))
        add_perspective_camera(location=(0.0, -2.05, 3.65), target=(0.0, -0.05, 0.12), lens_mm=54.0)
        add_shadow_catcher(z=0.0, size=10.0)

        add_area_light("Key", (-2.1, 1.8, 3.3), (0, 0, 0.15), energy=220, size=2.2, color=(1.0, 0.96, 0.90))
        add_area_light("Coat", (2.2, -1.6, 2.5), (0, 0, 0.15), energy=120, size=2.2, color=coat_col)

        # Thick 3D machined filter mount barrel with exterior knurling
        barrel = add_lathe("FilterMount3D", [
            (0.76, 0.00), (0.90, 0.00), (0.93, 0.03), (0.93, 0.24),
            (0.89, 0.29), (0.78, 0.29), (0.75, 0.24), (0.75, 0.04), (0.76, 0.00)
        ], segments=200, knurl_amp=0.009, knurl_teeth=52, knurl_z_min=0.03, knurl_z_max=0.24)
        barrel.data.materials.append(make_metal_mat("FilterTitanium", (0.20, 0.19, 0.18), metallic=0.90, roughness=0.24))

        # Thick curved meniscus glass element inside the 3D barrel
        glass = add_lathe("GlassElement3D", [
            (0.00, 0.265), (0.36, 0.258), (0.64, 0.236), (0.765, 0.212),
            (0.765, 0.08), (0.00, 0.08)
        ], segments=128)
        gmat = bpy.data.materials.new("OpticalMeniscus")
        gmat.use_nodes = True
        nt = gmat.node_tree
        nt.nodes.clear()
        out = nt.nodes.new("ShaderNodeOutputMaterial")
        bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
        set_bsdf(bsdf, "Base Color", (*glass_col, 1.0))
        set_bsdf(bsdf, "Metallic", 0.03)
        set_bsdf(bsdf, "Roughness", rough)
        set_bsdf(bsdf, "IOR", 1.54)
        set_bsdf(bsdf, "Transmission Weight", trans)
        set_bsdf(bsdf, "Coat Weight", 0.78)
        set_bsdf(bsdf, "Coat Roughness", 0.03)
        set_bsdf(bsdf, "Coat Tint", (*coat_col, 1.0))
        nt.links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])
        glass.data.materials.append(gmat)

        # Colored optical floor chamber behind glass + subtle internal glow so caustic tint reads richly
        chamber = add_lathe("Chamber", [(0.0, 0.05), (0.75, 0.05), (0.75, 0.075), (0.0, 0.075)], segments=96)
        chamber.data.materials.append(make_metal_mat("ChamberMat", back_col, metallic=0.4, roughness=0.45))

        bpy.context.scene.render.resolution_x = 160
        bpy.context.scene.render.resolution_y = 160
        bpy.context.scene.render.filepath = os.path.join(OUT_DIR, filename)
        bpy.ops.render.render(write_still=True)


def render_film_slot():
    clear_scene()
    setup_cycles(samples=48, transparent=True, raw_color=False)
    setup_studio_world(strength=0.42, color=(0.14, 0.14, 0.15, 1.0))
    add_perspective_camera(location=(0.0, -0.75, 4.10), target=(0.0, 0.0, 0.05), lens_mm=56.0)
    add_shadow_catcher(z=0.0, size=10.0)

    add_area_light("Key", (-2.2, 2.0, 3.6), (0, 0, 0.1), energy=200, size=2.6, color=(1.0, 0.95, 0.88))
    add_area_light("Rim", (2.2, -1.8, 2.2), (0, 0, 0.1), energy=100, size=2.0, color=(0.85, 0.90, 1.0))

    # Sculpted titanium film-magazine slot cap with beveled overhang lip & dark interior slit
    bpy.ops.mesh.primitive_cube_add(size=1.0, location=(0.0, 0.18, 0.10))
    cap = bpy.context.active_object
    cap.scale = (1.68, 0.42, 0.16)
    bpy.ops.object.transform_apply(scale=True)
    bev = cap.modifiers.new("Bevel", "BEVEL")
    bev.width = 0.045
    bev.segments = 5
    cap.data.materials.append(make_metal_mat("SlotTitanium", (0.42, 0.40, 0.38), metallic=0.92, roughness=0.26))

    # Dark recessed slit mouth beneath lip
    bpy.ops.mesh.primitive_cube_add(size=1.0, location=(0.0, -0.02, 0.045))
    slit = bpy.context.active_object
    slit.scale = (1.50, 0.14, 0.065)
    slit.data.materials.append(make_metal_mat("SlitInterior", (0.015, 0.014, 0.014), metallic=0.2, roughness=0.75))

    bpy.context.scene.render.resolution_x = 240
    bpy.context.scene.render.resolution_y = 96
    bpy.context.scene.render.filepath = os.path.join(OUT_DIR, "th_film_slot.png")
    bpy.ops.render.render(write_still=True)


def render_knob_3d():
    clear_scene()
    setup_cycles(samples=48, transparent=True, raw_color=False)
    setup_studio_world(strength=0.42, color=(0.14, 0.14, 0.15, 1.0))
    add_perspective_camera(location=(0.0, -1.75, 3.85), target=(0.0, -0.05, 0.12), lens_mm=54.0)
    add_shadow_catcher(z=0.0, size=10.0)

    add_area_light("Key", (-2.0, 1.8, 3.4), (0, 0, 0.15), energy=200, size=2.4, color=(1.0, 0.95, 0.88))
    add_area_light("Rim", (2.2, -1.6, 2.2), (0, 0, 0.15), energy=115, size=2.0, color=(0.84, 0.90, 1.0))

    knob = add_lathe("Knob3D", [
        (0.00, 0.00), (0.88, 0.00), (0.91, 0.03), (0.91, 0.25),
        (0.84, 0.31), (0.18, 0.31), (0.00, 0.30)
    ], segments=220, knurl_amp=0.014, knurl_teeth=56, knurl_z_min=0.02, knurl_z_max=0.26)
    knob.data.materials.append(make_metal_mat("KnobTitanium", (0.45, 0.43, 0.41), metallic=0.92, roughness=0.24))

    # Amber index dot recessed near top rim
    bpy.ops.mesh.primitive_cylinder_add(vertices=32, radius=0.075, depth=0.03, location=(0.0, 0.62, 0.305))
    dot = bpy.context.active_object
    dot.data.materials.append(make_metal_mat("AmberDot", (0.90, 0.44, 0.10), metallic=0.5, roughness=0.22))

    bpy.context.scene.render.resolution_x = 180
    bpy.context.scene.render.resolution_y = 180
    bpy.context.scene.render.filepath = os.path.join(OUT_DIR, "th_knob3d.png")
    bpy.ops.render.render(write_still=True)


def render_titanium_plate_tile():
    clear_scene()
    setup_cycles(samples=32, transparent=False, raw_color=False)
    setup_studio_world(strength=0.45, color=(0.24, 0.235, 0.225, 1.0))
    cam_data = bpy.data.cameras.new("OrthoCam")
    cam_data.type = "ORTHO"
    cam_data.ortho_scale = 2.0
    cam = bpy.data.objects.new("OrthoCam", cam_data)
    bpy.context.collection.objects.link(cam)
    cam.location = (0, 0, 3.0)
    bpy.context.scene.camera = cam

    add_area_light("FlatKey", (0, 0, 4.0), (0, 0, 0), energy=140, size=9.0, color=(1.0, 0.97, 0.94))

    bpy.ops.mesh.primitive_plane_add(size=2.6, location=(0, 0, 0))
    plane = bpy.context.active_object
    mat = bpy.data.materials.new("BrushedTitaniumTile")
    mat.use_nodes = True
    nt = mat.node_tree
    nt.nodes.clear()
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
    set_bsdf(bsdf, "Base Color", (0.64, 0.61, 0.57, 1.0))
    set_bsdf(bsdf, "Metallic", 0.82)
    set_bsdf(bsdf, "Roughness", 0.36)
    set_bsdf(bsdf, "Specular IOR Level", 0.5)

    # Seamless horizontal brushed micro-streaks via periodic 4D mapping on V
    tc = nt.nodes.new("ShaderNodeTexCoord")
    sep = nt.nodes.new("ShaderNodeSeparateXYZ")
    nt.links.new(tc.outputs["UV"], sep.inputs["Vector"])

    def trig(sock):
        m = nt.nodes.new("ShaderNodeMath")
        m.operation = "MULTIPLY"
        m.inputs[1].default_value = 2.0 * math.pi
        nt.links.new(sock, m.inputs[0])
        s = nt.nodes.new("ShaderNodeMath")
        s.operation = "SINE"
        nt.links.new(m.outputs["Value"], s.inputs[0])
        c = nt.nodes.new("ShaderNodeMath")
        c.operation = "COSINE"
        nt.links.new(m.outputs["Value"], c.inputs[0])
        return s.outputs["Value"], c.outputs["Value"]

    su, cu = trig(sep.outputs["X"])
    sv, cv = trig(sep.outputs["Y"])

    # Stretch along X (low freq U, high freq V) for fine horizontal brushed titanium grain
    mu1 = nt.nodes.new("ShaderNodeMath"); mu1.operation = "MULTIPLY"; mu1.inputs[1].default_value = 0.25; nt.links.new(su, mu1.inputs[0])
    mu2 = nt.nodes.new("ShaderNodeMath"); mu2.operation = "MULTIPLY"; mu2.inputs[1].default_value = 0.25; nt.links.new(cu, mu2.inputs[0])
    comb = nt.nodes.new("ShaderNodeCombineXYZ")
    nt.links.new(mu1.outputs["Value"], comb.inputs["X"])
    nt.links.new(mu2.outputs["Value"], comb.inputs["Y"])
    nt.links.new(sv, comb.inputs["Z"])

    noise = nt.nodes.new("ShaderNodeTexNoise")
    noise.noise_dimensions = "4D"
    noise.inputs["Scale"].default_value = 28.0
    noise.inputs["Detail"].default_value = 4.0
    nt.links.new(comb.outputs["Vector"], noise.inputs["Vector"])
    nt.links.new(cv, noise.inputs["W"])

    bump = nt.nodes.new("ShaderNodeBump")
    bump.inputs["Strength"].default_value = 0.06
    bump.inputs["Distance"].default_value = 0.002
    nt.links.new(noise.outputs["Fac"], bump.inputs["Height"])
    nt.links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])
    nt.links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])
    plane.data.materials.append(mat)

    bpy.context.scene.render.resolution_x = 256
    bpy.context.scene.render.resolution_y = 256
    bpy.context.scene.render.filepath = os.path.join(OUT_DIR, "th_titanium_plate.png")
    bpy.ops.render.render(write_still=True)


if __name__ == "__main__":
    render_shutter_3d_sequence()
    render_drum_sprite_sheet()
    render_filter_lenses_3d()
    render_film_slot()
    render_knob_3d()
    render_titanium_plate_tile()
    print("Rendered full 3D perspective studio hardware assets to", OUT_DIR)
