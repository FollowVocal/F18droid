import struct, math, random
def f32(x): return struct.unpack('<f', struct.pack('<f', x))[0]
def addr(i, n, mode):
    if mode == 'ClampToEdge': return min(max(i,0),n-1)
    if mode == 'ClampToBorder': return None if i<0 or i>=n else i
    if mode == 'ClampToZero': return None if i<0 or i>=n else i
    if mode == 'Repeat': return i % n
    if mode == 'MirroredRepeat':
        k = i % (2*n)
        return k if k < n else 2*n-1-k
    raise ValueError(mode)
def texel_from_norm(u, n, mode):
    # nearest normalized sampling with f32 arithmetic used by SPIR-V: floor(u * n)
    i = math.floor(f32(f32(u) * f32(n)))
    return addr(i, n, mode)
def model_a(x, n, o, mode):
    # coordinate x in pixel units, sampler hands centre (floor(x)+0.5)/n, Vulkan Offset adds o to texel
    i = math.floor(f32(f32((math.floor(x)+0.5)) * f32(1.0/n)) * f32(n)) + o
    return addr(i, n, mode)
def model_b(x, n, o, mode):
    # moved centre: floor(x)+o+0.5, no Offset operand
    coord = f32(f32(math.floor(x) + o) + 0.5)
    u = f32(coord * f32(1.0/n))
    i = math.floor(f32(u * f32(n)))
    return addr(i, n, mode)
modes=['ClampToEdge','ClampToZero','ClampToBorder','Repeat','MirroredRepeat']
checked=0
for n in [1,2,3,7,64,255,256,1024,16384]:
    # dense plus edge, fractional, negative and subnormal coordinates
    xs=[i/8.0 for i in range(-64, n*8+64+1)]
    xs += [0.0,-0.0,1e-40,-1e-40,0.49999997,0.5,0.99999994,1.0,n-1+0.99999994,n-0.49999997,n-0.5,n-0.0000001,float(n),float(n)+0.49999997]
    random.seed(108)
    xs += [random.uniform(-2*n-20, 2*n+20) for _ in range(500)]
    for mode in modes:
        for x in xs:
            for o in range(-8,8):
                a=model_a(x,n,o,mode); b=model_b(x,n,o,mode)
                if a!=b:
                    print('MISMATCH',n,mode,repr(x),o,a,b); raise SystemExit(1)
                checked+=1
print('EQUIV PASS: comparisons=',checked,'modes=',len(modes),'sizes=9','offsets=-8..7')
