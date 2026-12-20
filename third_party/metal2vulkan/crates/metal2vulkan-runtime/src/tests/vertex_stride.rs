//! #2772 experiment B on a real Vulkan device (Lavapipe under `m2v_cpu_icd`): vertex strides and
//! attribute offsets beyond the device's fixed-function limits are pulled by the shader, and their
//! rendered pixels equal the same vertex data drawn through the normal fixed-function path.
//!
//! The synthetic AIR vertex functions take `[[stage_in]]` float4 position and float4 color.  The
//! fragment returns the color.  A baseline draw (stride 32, offsets 0/16) is the reference; each
//! over-limit case renders the same three vertices with the same colors at spaced addresses and
//! must match the baseline pixel for pixel.  Cases cover maximum-allowed stride 2048, over-limit
//! stride 4096, over-limit offset 2048, unaligned offset 18, two vertex buffers, a Float2 position
//! format, and an instanced buffer with step function Instance.

#[cfg(any(m2v_gpu, m2v_cpu_icd))]
mod on_device {
    use crate::tests::command::on_device::each_device;
    use crate::tests::draw::on_device::{floats, pass, read, run, target, Buffers};
    use crate::{
        ColorAttachmentDescriptor, Device, Error, FunctionDescriptor, Library, PixelFormat,
        PrimitiveType, RenderPipelineDescriptor, RenderPipelineState, StageSource, TextureUsage,
        VertexDescriptor,
    };
    use metal2vulkan::metal::{VertexFormat, VertexStepFunction};
    use metal2vulkan::pipeline::{VertexAttributeDescriptor, VertexBufferLayoutDescriptor};
    use metal2vulkan_devtools::{llvm_assemble_text, AssembleError};

    /// Vertex positions covering the 8x8 target, with distinct colors per vertex.
    fn vertex_values() -> [f32; 3 * 4 + 3 * 4] {
        let mut v = [
            // positions
            -1.0f32, -1.0, 0.0, 1.0, 3.0, -1.0, 0.0, 1.0, -1.0, 3.0, 0.0, 1.0,
            // colors: red, green, blue
            1.0, 0.0, 0.0, 1.0, 0.0, 1.0, 0.0, 1.0, 0.0, 0.0, 1.0, 1.0,
        ];
        v[3] = 1.0;
        v
    }

    fn air() -> String {
        r#"target datalayout = "e-p:64:64:64-i1:8:8-i8:8:8-i16:16:16-i32:32:32-i64:64:64-f32:32:32-f64:64:64-v16:16:16-v24:32:32-v32:32:32-v48:64:64-v64:64:64-v96:128:128-v128:128:128-v192:256:256-v256:256:256-v512:512:512-v1024:1024:1024-n8:16:32"
target triple = "air64_v28-apple-macosx26.0.0"

define <{ <4 x float>, <4 x float>, <4 x float> }> @stride_vertex(<4 x float> %pos, <4 x float> %color) {
entry:
  %r0 = insertvalue <{ <4 x float>, <4 x float>, <4 x float> }> undef, <4 x float> %pos, 0
  %r1 = insertvalue <{ <4 x float>, <4 x float>, <4 x float> }> %r0, <4 x float> %color, 1
  %r2 = insertvalue <{ <4 x float>, <4 x float>, <4 x float> }> %r1, <4 x float> %color, 2
  ret <{ <4 x float>, <4 x float>, <4 x float> }> %r2
}

define <{ <4 x float>, <4 x float>, <4 x float> }> @stride_vertex_f2(<2 x float> %p2, <4 x float> %color) {
entry:
  %x = extractelement <2 x float> %p2, i64 0
  %y = extractelement <2 x float> %p2, i64 1
  %q0 = insertelement <4 x float> poison, float %x, i64 0
  %q1 = insertelement <4 x float> %q0, float %y, i64 1
  %q2 = insertelement <4 x float> %q1, float 0.000000e+00, i64 2
  %pos = insertelement <4 x float> %q2, float 1.000000e+00, i64 3
  %r0 = insertvalue <{ <4 x float>, <4 x float>, <4 x float> }> undef, <4 x float> %pos, 0
  %r1 = insertvalue <{ <4 x float>, <4 x float>, <4 x float> }> %r0, <4 x float> %color, 1
  %r2 = insertvalue <{ <4 x float>, <4 x float>, <4 x float> }> %r1, <4 x float> %color, 2
  ret <{ <4 x float>, <4 x float>, <4 x float> }> %r2
}

define <4 x float> @stride_fragment(<4 x float> %pos, <4 x float> %shade, <4 x float> %color) {
entry:
  ret <4 x float> %shade
}

!air.vertex = !{!0, !20}
!0 = !{ptr @stride_vertex, !1, !6}
!1 = !{!2, !3, !4}
!2 = !{!"air.position", !"air.arg_type_name", !"float4", !"air.arg_name", !"position"}
!3 = !{!"air.vertex_output", !"generated(5shadeDv4_f)", !"air.arg_type_name", !"float4", !"air.arg_name", !"shade"}
!4 = !{!"air.vertex_output", !"generated(5colorDv4_f)", !"air.arg_type_name", !"float4", !"air.arg_name", !"color"}
!6 = !{!7, !8}
!7 = !{i32 0, !"air.vertex_input", !"air.location_index", i32 0, i32 1, !"air.arg_type_name", !"float4", !"air.arg_name", !"position"}
!8 = !{i32 1, !"air.vertex_input", !"air.location_index", i32 1, i32 1, !"air.arg_type_name", !"float4", !"air.arg_name", !"color"}
!20 = !{ptr @stride_vertex_f2, !21, !25}
!21 = !{!2, !3, !4}
!25 = !{!26, !8}
!26 = !{i32 0, !"air.vertex_input", !"air.location_index", i32 0, i32 1, !"air.arg_type_name", !"float2", !"air.arg_name", !"position2"}
!air.fragment = !{!10}
!10 = !{ptr @stride_fragment, !11, !13}
!11 = !{!12}
!12 = !{!"air.render_target", i32 0, i32 0, !"air.arg_type_name", !"float4"}
!13 = !{!14, !15, !16}
!14 = !{i32 0, !"air.position", !"air.center", !"air.no_perspective", !"air.arg_type_name", !"float4", !"air.arg_name", !"position", !"air.arg_unused"}
!15 = !{i32 1, !"air.fragment_input", !"generated(5shadeDv4_f)", !"air.center", !"air.perspective", !"air.arg_type_name", !"float4", !"air.arg_name", !"shade"}
!16 = !{i32 2, !"air.fragment_input", !"generated(5colorDv4_f)", !"air.center", !"air.perspective", !"air.arg_type_name", !"float4", !"air.arg_name", !"color", !"air.arg_unused"}
"#
        .to_string()
    }

    fn library() -> Option<Library> {
        match llvm_assemble_text(&air()) {
            Ok(bitcode) => Some(Library::from_air(&bitcode).expect("the vertex stride library")),
            Err(AssembleError::Missing(why)) => {
                eprintln!("SKIPPED: {why}");
                None
            }
            Err(error) => panic!("vertex_stride: {error:?}"),
        }
    }

    #[derive(Clone, Copy)]
    enum Layout {
        Float4,
        Float2,
    }

    /// Layout of one draw: descriptors for buffer 0 and buffer 1, positions and colors in the
    /// buffers in the same address arrangement the vertex descriptor names.
    struct Case {
        name: &'static str,
        /// Buffer 0 layout: stride, position offset, format.
        b0: (u32, u32, Layout),
        /// Attribute 1 (color) location: buffer, stride, offset, format, step function.
        color: (u32, u32, u32, VertexFormat, VertexStepFunction),
        /// Color offset in buffer 1 when the color is in a second buffer; ignored otherwise.
        color_in_second: Option<(u32, u32)>,
    }

    fn place(bytes: &mut [u8], dst: usize, values: &[f32]) {
        let b = floats(values);
        bytes[dst..dst + b.len()].copy_from_slice(&b);
    }

    fn buffers_for(case: &Case) -> Vec<(u32, Vec<u8>)> {
        let values = vertex_values();
        let (b0_stride, pos_off, pos_layout) = case.b0;
        let (color_buf, color_stride, color_off, _, _) = case.color;
        let pos_len = match pos_layout {
            Layout::Float4 => 16,
            Layout::Float2 => 8,
        };
        if color_buf == 0 {
            let stride = b0_stride as usize;
            let mut out = vec![0u8; 3 * stride + color_off as usize + 16];
            for i in 0..3 {
                let base = i * stride;
                match pos_layout {
                    Layout::Float4 => place(&mut out, base + pos_off as usize, &values[i * 4..i * 4 + 4]),
                    Layout::Float2 => place(&mut out, base + pos_off as usize, &values[i * 4..i * 4 + 2]),
                }
                place(&mut out, base + color_off as usize, &values[12 + i * 4..12 + i * 4 + 4]);
            }
            vec![(0, out)]
        } else {
            // Positions in buffer 0.
            let mut b0 = vec![0u8; 3 * b0_stride as usize + pos_off as usize + pos_len];
            for i in 0..3 {
                match pos_layout {
                    Layout::Float4 => place(&mut b0, i * b0_stride as usize + pos_off as usize, &values[i * 4..i * 4 + 4]),
                    Layout::Float2 => place(&mut b0, i * b0_stride as usize + pos_off as usize, &values[i * 4..i * 4 + 2]),
                }
            }
            // Colors in buffer 1.
            let (_, stride1) = case.color_in_second.unwrap_or((color_buf, color_stride));
            let mut b1 = vec![0u8; 3 * stride1 as usize + color_off as usize + 16];
            for i in 0..3 {
                place(&mut b1, i * stride1 as usize + color_off as usize, &values[12 + i * 4..12 + i * 4 + 4]);
            }
            vec![(0, b0), (1, b1)]
        }
    }

    fn descriptor(lib: &Library, case: &Case) -> RenderPipelineDescriptor {
        let vertex_name = match case.b0.2 {
            Layout::Float4 => "stride_vertex",
            Layout::Float2 => "stride_vertex_f2",
        };
        let v = lib.function(vertex_name).expect("vertex function");
        let f = lib.function("stride_fragment").expect("fragment function");
        let mut d = RenderPipelineDescriptor::new(StageSource::Function(FunctionDescriptor::new(v)));
        d.fragment = Some(StageSource::Function(FunctionDescriptor::new(f)));
        d.color_attachments[0] = Some(ColorAttachmentDescriptor::new(PixelFormat::RGBA8Unorm));
        let mut vd = VertexDescriptor::new();
        let (b0_stride, pos_off, pos_layout) = case.b0;
        let pos_format = match pos_layout {
            Layout::Float4 => VertexFormat::Float4,
            Layout::Float2 => VertexFormat::Float2,
        };
        vd.attributes.insert(0, VertexAttributeDescriptor::new(pos_format, pos_off, 0));
        vd.layouts.insert(0, VertexBufferLayoutDescriptor::new(Some(b0_stride)));
        let (color_buf, color_stride, color_off, color_format, step) = case.color;
        vd.attributes.insert(1, VertexAttributeDescriptor::new(color_format, color_off, color_buf));
        vd.layouts.insert(color_buf, {
            let mut l = VertexBufferLayoutDescriptor::new(Some(color_stride));
            l.step_function = step;
            l
        });
        d.vertex_descriptor = Some(vd);
        d
    }

    fn state(name: &str, device: &Device, d: &RenderPipelineDescriptor) -> RenderPipelineState {
        let s = (device.new_render_pipeline_state(d, |samplers| {
            assert!(samplers.is_empty(), "{name}: no samplers in vertex stride draw: {samplers:?}");
            Ok(vec![])
        }))
        .unwrap_or_else(|e| panic!("{name}: {e}"));
        (s.finish_pipeline()).unwrap_or_else(|e| panic!("{name}: finish: {e}"));
        s
    }

    fn render(name: &str, device: &Device, lib: &Library, case: &Case) -> Vec<u8> {
        let d = descriptor(lib, case);
        let st = state(name, device, &d);
        let mut bufs = Buffers::new(device);
        let data = buffers_for(case);
        let mut bound = Vec::new();
        for (slot, bytes) in &data {
            bound.push((*slot, bufs.of(device, bytes)));
        }
        let color = target(device, PixelFormat::RGBA8Unorm, TextureUsage::RENDER_TARGET);
        let queue = device.new_command_queue(1).expect("a queue");
        let cb = queue.command_buffer().expect("a command buffer");
        let mut enc = (cb.render_command_encoder(&pass(&color, None)))
            .unwrap_or_else(|e| panic!("{name}: {e}"));
        let op = |r: Result<(), Error>| r.unwrap_or_else(|e| panic!("{name}: {e}"));
        op(enc.set_render_pipeline_state(&st));
        for (slot, buf) in &bound {
            op(enc.set_vertex_buffer(Some(buf), 0, *slot));
        }
        op(enc.draw_primitives(PrimitiveType::Triangle, 0, 3, 1, 0));
        enc.end_encoding();
        run(name, &cb);
        read(&color, 4)
    }

    #[test]
    fn every_over_limit_stride_offset_format_and_instanced_draw_matches_the_fixed_path() {
        let Some(lib) = library() else { return };
        let baseline = Case {
            name: "baseline_stride32_off0_16",
            b0: (32, 0, Layout::Float4),
            color: (0, 32, 16, VertexFormat::Float4, VertexStepFunction::PerVertex),
            color_in_second: None,
        };
        let cases = [
            baseline,
            Case {
                name: "max_allowed_stride_2048",
                b0: (2048, 0, Layout::Float4),
                color: (0, 2048, 16, VertexFormat::Float4, VertexStepFunction::PerVertex),
                color_in_second: None,
            },
            Case {
                name: "over_limit_stride_4096",
                b0: (4096, 0, Layout::Float4),
                color: (0, 4096, 16, VertexFormat::Float4, VertexStepFunction::PerVertex),
                color_in_second: None,
            },
            Case {
                name: "over_limit_offset_2048",
                b0: (64, 0, Layout::Float4),
                color: (0, 64, 2048, VertexFormat::Float4, VertexStepFunction::PerVertex),
                color_in_second: None,
            },
            Case {
                name: "unaligned_offset_18",
                b0: (64, 0, Layout::Float4),
                color: (0, 64, 18, VertexFormat::Float4, VertexStepFunction::PerVertex),
                color_in_second: None,
            },
            Case {
                name: "two_vertex_buffers_pull_pos_4096",
                b0: (4096, 0, Layout::Float4),
                color: (1, 64, 16, VertexFormat::Float4, VertexStepFunction::PerVertex),
                color_in_second: Some((1, 64)),
            },
            Case {
                name: "float2_position_stride_4096",
                b0: (4096, 0, Layout::Float2),
                color: (0, 4096, 16, VertexFormat::Float4, VertexStepFunction::PerVertex),
                color_in_second: None,
            },
            Case {
                name: "instanced_color_buffer_stride_4096",
                b0: (32, 0, Layout::Float4),
                color: (1, 4096, 16, VertexFormat::Float4, VertexStepFunction::PerInstance),
                color_in_second: Some((1, 4096)),
            },
        ];
        each_device("vertex_stride_draw", |name, _, device| {
            let reference = render(&format!("{name}/baseline"), &device, &lib, &cases[0]);
            for case in &cases[1..] {
                let got = render(&format!("{name}/{}", case.name), &device, &lib, case);
                assert_eq!(got.len(), reference.len(), "{name}/{}", case.name);
                if case.name == "instanced_color_buffer_stride_4096" {
                    // Every vertex of instance 0 takes the one per-instance color (vertex 0's
                    // red), so the whole target is (255, 0, 0, 255).
                    for (i, texel) in got.chunks(4).enumerate() {
                        assert!(
                            texel[0].abs_diff(255) <= 1
                                && texel[1] <= 1
                                && texel[2] <= 1
                                && texel[3].abs_diff(255) <= 1,
                            "{name}/{}: pixel {i} = {texel:?}, expected solid red (per-instance step)",
                            case.name
                        );
                    }
                    println!("{name}/{}: instanced StepFunction::Instance color and stride pull rendered solid red", case.name);
                    continue;
                }
                let mismatches: Vec<_> = got
                    .iter()
                    .zip(&reference)
                    .enumerate()
                    .filter(|(_, (g, r))| g.abs_diff(**r) > 1)
                    .take(8)
                    .collect();
                assert!(
                    mismatches.is_empty(),
                    "{name}/{}: pixel bytes differ from fixed baseline: {:?}",
                    case.name,
                    mismatches
                );
                println!("{name}/{}: pulled pixels match fixed baseline ({} bytes)", case.name, got.len());
            }
        });
    }
}
