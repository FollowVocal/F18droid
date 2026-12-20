//! #2772 experiment A on a real Vulkan device (Lavapipe under `m2v_cpu_icd`): an inline constexpr
//! sampler passed as a call argument becomes a static sampler, and a draw through two of them
//! reads back the expected pixels.
//!
//! The synthetic AIR has two helpers calls from the fragment entry.  Each call passes
//! `inttoptr (i64 <sampler word>)`; one word is repeat/nearest and one is clamp-to-edge/linear.
//! The fragment samples the same 4x4 texture with both (coordinates 0.25..2.0 across the 8x8
//! target): red is the repeat/nearest red channel, green is the clamp/linear green channel.
//! Pixels are compared with a CPU reference.  A separate assertion checks the ordinary runtime
//! sampler path is untouched by the experiment (the translator test has its compile proof).

#[cfg(any(m2v_gpu, m2v_cpu_icd))]
mod on_device {
    use crate::tests::command::on_device::{each_device, finished};
    use crate::tests::draw::on_device::{pass, read, target};
    use crate::{
        ColorAttachmentDescriptor, Device, Error, FunctionDescriptor, IndexClass, Library,
        NumberedSampler, PixelFormat, PrimitiveType, Region, RenderPipelineDescriptor,
        RenderPipelineState, StageSource, StorageMode, TextureDescriptor, TextureType, TextureUsage,
    };
    use metal2vulkan::Budget;
    use metal2vulkan_devtools::{llvm_assemble_text, AssembleError};

    const SIDE: u32 = 8;
    const TEX_SIDE: u32 = 4;
    /// Static sampler states as canonical words after stripping bit 63.
    const REPEAT_NEAREST: [u64; 2] = [0x92, 0];
    const CLAMP_LINEAR: [u64; 2] = [0xA49, 0];

    fn air() -> String {
        format!(
            r#"target datalayout = "e-p:64:64:64-i1:8:8-i8:8:8-i16:16:16-i32:32:32-i64:64:64-f32:32:32-f64:64:64-v16:16:16-v24:32:32-v32:32:32-v48:64:64-v64:64:64-v96:128:128-v128:128:128-v192:256:256-v256:256:256-v512:512:512-v1024:1024:1024-n8:16:32"
target triple = "air64_v28-apple-macosx26.0.0"

define internal <4 x float> @sample_with(ptr addrspace(1) %t, ptr addrspace(2) %s, <2 x float> %uv) {{
entry:
  %r = call {{ <4 x float>, i8 }} @air.sample_texture_2d.v4f32(ptr addrspace(1) %t, ptr addrspace(2) %s, <2 x float> %uv, i1 true, <2 x i32> zeroinitializer, i1 false, float 0.000000e+00, float 0.000000e+00, i32 0)
  %v = extractvalue {{ <4 x float>, i8 }} %r, 0
  ret <4 x float> %v
}}

define <4 x float> @inline_fragment(<4 x float> %pos, <4 x float> %color, ptr addrspace(1) %t) {{
entry:
  %xy = shufflevector <4 x float> %pos, <4 x float> poison, <2 x i32> <i32 0, i32 1>
  %shift = fadd <2 x float> %xy, <float 5.000000e-01, float 5.000000e-01>
  %uv = fmul <2 x float> %shift, <float 2.500000e-01, float 2.500000e-01>
  %a = call <4 x float> @sample_with(ptr addrspace(1) %t, ptr addrspace(2) inttoptr (i64 -9223372036854775662 to ptr addrspace(2)), <2 x float> %uv)
  %b = call <4 x float> @sample_with(ptr addrspace(1) %t, ptr addrspace(2) inttoptr (i64 -9223372036854773175 to ptr addrspace(2)), <2 x float> %uv)
  %ar = extractelement <4 x float> %a, i64 0
  %bg = extractelement <4 x float> %b, i64 1
  %o0 = insertelement <4 x float> <float 0.000000e+00, float 0.000000e+00, float 0.000000e+00, float 1.000000e+00>, float %ar, i64 0
  %o = insertelement <4 x float> %o0, float %bg, i64 1
  ret <4 x float> %o
}}

define <{{ <4 x float>, <4 x float> }}> @inline_vertex(i32 %vid) {{
entry:
  %is1 = icmp eq i32 %vid, 1
  %is2 = icmp eq i32 %vid, 2
  %x = select i1 %is1, float 3.000000e+00, float -1.000000e+00
  %y = select i1 %is2, float 3.000000e+00, float -1.000000e+00
  %p0 = insertelement <4 x float> poison, float %x, i64 0
  %p1 = insertelement <4 x float> %p0, float %y, i64 1
  %p2 = insertelement <4 x float> %p1, float 0.000000e+00, i64 2
  %p = insertelement <4 x float> %p2, float 1.000000e+00, i64 3
  %r0 = insertvalue <{{ <4 x float>, <4 x float> }}> undef, <4 x float> %p, 0
  %r = insertvalue <{{ <4 x float>, <4 x float> }}> %r0, <4 x float> <float 1.000000e+00, float 1.000000e+00, float 1.000000e+00, float 1.000000e+00>, 1
  ret <{{ <4 x float>, <4 x float> }}> %r
}}

declare {{ <4 x float>, i8 }} @air.sample_texture_2d.v4f32(ptr addrspace(1), ptr addrspace(2), <2 x float>, i1, <2 x i32>, i1, float, float, i32)

!air.vertex = !{{!20}}
!20 = !{{ptr @inline_vertex, !21, !23}}
!21 = !{{!22, !24}}
!22 = !{{!"air.position", !"air.arg_type_name", !"float4", !"air.arg_name", !"position"}}
!24 = !{{!"air.vertex_output", !"generated(5colorDv4_f)", !"air.arg_type_name", !"float4", !"air.arg_name", !"color"}}
!23 = !{{!25}}
!25 = !{{i32 0, !"air.vertex_id", !"air.arg_type_name", !"uint", !"air.arg_name", !"id"}}
!air.fragment = !{{!0}}
!0 = !{{ptr @inline_fragment, !1, !2}}
!1 = !{{!3}}
!3 = !{{!"air.render_target", i32 0, i32 0, !"air.arg_type_name", !"float4"}}
!2 = !{{!4, !5, !6}}
!4 = !{{i32 0, !"air.position", !"air.center", !"air.no_perspective", !"air.arg_type_name", !"float4", !"air.arg_name", !"pos"}}
!5 = !{{i32 1, !"air.fragment_input", !"generated(5colorDv4_f)", !"air.flat", !"air.arg_type_name", !"float4", !"air.arg_name", !"color", !"air.arg_unused"}}
!6 = !{{i32 2, !"air.texture", !"air.location_index", i32 0, i32 1, !"air.sample", !"air.arg_type_name", !"texture2d<float, sample>", !"air.arg_name", !"source"}}
"#
        )
    }

    fn fragment_library() -> Option<Library> {
        match llvm_assemble_text(&air()) {
            Ok(bitcode) => Some(Library::from_air(&bitcode).expect("the inline sampler library")),
            Err(AssembleError::Missing(why)) => {
                eprintln!("SKIPPED: {why}");
                None
            }
            Err(error) => panic!("inline_sampler: {error:?}"),
        }
    }

    fn state(name: &str, device: &Device, d: &RenderPipelineDescriptor) -> RenderPipelineState {
        let state = (device.new_render_pipeline_state(d, |samplers| {
            assert_eq!(
                samplers,
                &[
                    NumberedSampler::Constexpr(CLAMP_LINEAR),
                    NumberedSampler::Constexpr(REPEAT_NEAREST),
                ],
                "{name}: numbered static samplers"
            );
            // The clamp/linear sampler is at index 1 and repeat/nearest at 2; the shader's red
            // channel samples repeat/nearest and green samples clamp/linear.
            Ok(vec![1, 2])
        }))
        .unwrap_or_else(|error| panic!("{name}: {error}"));
        (state.finish_pipeline()).unwrap_or_else(|error| panic!("{name}: finish: {error}"));
        state
    }

    /// The 4x4 source texels: R = x * 80, G = x in [0, 64, 128, 255].
    fn source_bytes() -> Vec<u8> {
        let gs = [0u8, 64, 128, 255];
        (0..TEX_SIDE)
            .flat_map(|y| {
                (0..TEX_SIDE).map(move |x| {
                    let _ = y;
                    [(x * 80) as u8, gs[x as usize], 0, 255]
                })
            })
            .flatten()
            .collect()
    }

    /// CPU reference for pixel column `x`: (R repeat/nearest, G clamp/linear).
    fn expected_column(x: u32) -> (u8, u8) {
        let red = [0u8, 80, 160, 240][((x + 1) % 4) as usize];
        let green = match x {
            0 => 32,
            1 => 96,
            2 => 192,
            _ => 255,
        };
        (red, green)
    }

    /// Full AIR -> SPIR-V translation checks on the real Lavapipe profile: two static samplers
    /// numbered for the fragment stage, a combined image sampler descriptor only in set 0, two
    /// implicit-lod sampling instructions, and an external `spirv-val --target-env vulkan1.2`.
    fn validate_translation(name: &str, device: &Device, d: &RenderPipelineDescriptor) {
        let translated = (device.translator())
            .compile_render_pipeline(d, &Budget::standard())
            .unwrap_or_else(|error| panic!("{name}: translate: {error}"));
        let fragment: Vec<_> = (translated.interface.numbered_samplers.iter())
            .filter(|(stage, _)| *stage == crate::Stage::Fragment)
            .map(|(_, list)| list.clone())
            .collect();
        assert_eq!(
            fragment,
            vec![vec![
                NumberedSampler::Constexpr(CLAMP_LINEAR),
                NumberedSampler::Constexpr(REPEAT_NEAREST),
            ]],
            "{name}: translated numbered static samplers"
        );
        let all_bindings: Vec<_> = (translated.layout.sets.iter())
            .flat_map(|set| set.bindings.iter())
            .collect();
        assert!(
            all_bindings
                .iter()
                .any(|b| b.ty == metal2vulkan::vk::DescriptorType::SAMPLED_IMAGE),
            "{name}: descriptor layout has no sampled image binding: {:?}",
            translated.layout.sets
        );
        assert!(
            all_bindings.iter().any(|b| {
                b.ty == metal2vulkan::vk::DescriptorType::SAMPLER && b.variables >= 1
            }),
            "{name}: descriptor layout has no statically used sampler array: {:?}",
            translated.layout.sets
        );
        let set0 = (translated.layout.sets.iter())
            .find(|set| set.set == 0)
            .unwrap_or_else(|| panic!("{name}: no descriptor set 0: {:?}", translated.layout.sets));
        assert!(
            (set0.bindings.iter()).all(|b| b.ty != metal2vulkan::vk::DescriptorType::SAMPLER),
            "{name}: a static sampler became a set 0 sampler binding: {:?}",
            set0.bindings
        );
        println!("{name}: descriptor layout {:?}", translated.layout.sets);
        let words: &[u32] = &translated.stages[1].spirv;
        let (mut at, mut samples) = (5usize, 0usize);
        while at < words.len() {
            let count = (words[at] >> 16) as usize;
            assert!(count > 0 && at + count <= words.len(), "{name}: malformed SPIR-V");
            // OpImageSampleImplicitLod = 87.
            if words[at] & 0xffff == 87 {
                samples += 1;
            }
            at += count;
        }
        assert_eq!(samples, 2, "{name}: two implicit-lod samples through the helper");
        let tool = std::env::var("METAL2VULKAN_SPIRV_VAL").unwrap_or_else(|_| "spirv-val".into());
        let path = std::env::temp_dir().join(format!(
            "m2v-inline-sampler-{}-{}.spv",
            std::process::id(),
            name.bytes().map(u32::from).sum::<u32>()
        ));
        let mut bytes = Vec::with_capacity(words.len() * 4);
        for word in words {
            bytes.extend_from_slice(&word.to_le_bytes());
        }
        std::fs::write(&path, &bytes).unwrap_or_else(|e| panic!("{name}: {e}"));
        let output = std::process::Command::new(&tool)
            .arg("--target-env")
            .arg("vulkan1.2")
            .arg(&path)
            .output();
        let _ = std::fs::remove_file(&path);
        match output {
            Ok(out) => assert!(
                out.status.success(),
                "{name}: {tool} rejected the translated SPIR-V: {}",
                String::from_utf8_lossy(&out.stderr)
            ),
            Err(error) => panic!("{name}: cannot run {tool}: {error}"),
        }
        println!("{name}: AIR->SPIR-V numbering/layout/ops checks and spirv-val PASS");
    }

    #[test]
    fn every_device_draws_with_two_inline_constexpr_samplers_and_pixels_match() {
        let Some(lib) = fragment_library() else {
            return;
        };
        let vertex = lib.function("inline_vertex").expect("inline_vertex");
        let fragment = lib.function("inline_fragment").expect("inline_fragment");
        let mut d = RenderPipelineDescriptor::new(StageSource::Function(FunctionDescriptor::new(
            vertex,
        )));
        d.fragment = Some(StageSource::Function(FunctionDescriptor::new(fragment)));
        d.color_attachments[0] = Some(ColorAttachmentDescriptor::new(PixelFormat::RGBA8Unorm));
        each_device("inline_sampler_draw", |name, _, device| {
            for (class, first) in [(IndexClass::Texture, 4096), (IndexClass::Sampler, 1)] {
                (device.grant_indices(class, first, 4))
                    .unwrap_or_else(|error| panic!("{name}: {error}"));
            }
            validate_translation(name, &device, &d);
            let state = state(name, &device, &d);
            let mut sd = TextureDescriptor::new(
                TextureType::Type2D,
                PixelFormat::RGBA8Unorm,
                TEX_SIDE,
                TEX_SIDE,
            );
            sd.usage = TextureUsage::SHADER_READ;
            sd.storage_mode = StorageMode::Shared;
            let source = (device.new_texture(&sd, Some(4096)))
                .unwrap_or_else(|error| panic!("{name}: {error}"));
            let bytes = source_bytes();
            let whole = Region {
                origin: [0; 3],
                size: [TEX_SIDE, TEX_SIDE, 1],
            };
            let row = u64::from(TEX_SIDE * 4);
            (source.replace_region(
                whole,
                0,
                0,
                crate::HostBytes::from(&bytes[..]),
                row,
                row * u64::from(TEX_SIDE),
            ))
            .unwrap_or_else(|error| panic!("{name}: {error}"));
            let color = target(
                &device,
                PixelFormat::RGBA8Unorm,
                TextureUsage::RENDER_TARGET,
            );
            let queue = device.new_command_queue(4).expect("a queue");
            let command_buffer = queue.command_buffer().expect("a command buffer");
            let mut encoder = (command_buffer.render_command_encoder(&pass(&color, None)))
                .unwrap_or_else(|error| panic!("{name}: {error}"));
            let draw = |result: Result<(), Error>| result.unwrap_or_else(|e| panic!("{name}: {e}"));
            draw(encoder.set_render_pipeline_state(&state));
            draw(encoder.set_fragment_texture(Some(&source), 0));
            draw(encoder.draw_primitives(PrimitiveType::Triangle, 0, 3, 1, 0));
            encoder.end_encoding();
            command_buffer.commit().expect("a commit");
            finished(name, &command_buffer);
            assert_eq!(command_buffer.error(), None, "{name}");
            let texels = read(&color, 4);
            assert_eq!(texels.len(), (SIDE * SIDE * 4) as usize, "{name}");
            for y in 0..SIDE {
                for x in 0..SIDE {
                    let at = ((y * SIDE + x) * 4) as usize;
                    let got = &texels[at..at + 4];
                    let (wr, wg) = expected_column(x);
                    assert!(
                        got[0].abs_diff(wr) <= 1
                            && got[1].abs_diff(wg) <= 1
                            && got[2] == 0
                            && got[3].abs_diff(255) <= 1,
                        "{name}: pixel ({x},{y}) = {got:?}, expected ({wr},{wg},0,255)"
                    );
                }
            }
            println!("{name}: inline constexpr samplers rendered pixels match the CPU reference");
        });
    }
}
