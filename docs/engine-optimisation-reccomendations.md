# Vulkan & RTX Renderer Optimisation Research Summary

## Executive Summary

After reviewing NVIDIA, Khronos, and Vulkan ray tracing documentation, the biggest trend in modern rendering is clear:

> Modern renderers are no longer focused on making each ray faster. They focus on making fewer rays look like more rays.

Technologies such as ReSTIR, RTXDI, temporal accumulation, path guiding, denoising, and hybrid rendering are responsible for most of the performance gains seen in modern AAA ray-traced engines.

---

# 1. Vulkan Engine Architecture

## Multi-Thread Everything

Unlike DX11/OpenGL, Vulkan does not hide significant driver work behind background threads.

High-performance Vulkan engines should parallelise:

- Command buffer recording
- Descriptor updates
- Resource creation
- Memory allocation
- Pipeline creation

A task-graph architecture is generally considered the preferred modern approach.

### Example

```text
Renderer
├── Terrain Thread
├── Water Thread
├── Vegetation Thread
├── Entity Thread
└── UI Thread
```

Each worker records command buffers independently.

### Benefits

- Better CPU scaling
- Lower frame times
- Improved utilisation of modern CPUs

---

## Pipeline Compilation

Pipeline creation is expensive.

Avoid:

- Runtime shader compilation
- Runtime PSO creation
- Per-frame pipeline recreation

Instead use:

- Pipeline caches
- Asynchronous compilation
- Specialisation constants

Pipeline stutters are often the single biggest source of poor frame pacing in Vulkan applications.

---

## Synchronisation

One of the most common Vulkan performance mistakes is over-synchronisation.

Avoid excessive:

- Pipeline barriers
- Memory barriers
- Queue waits

Every unnecessary barrier can flush portions of the GPU pipeline and reduce parallelism.

### Rule

Use the most precise barrier possible.

---

# 2. Memory Management

## Large Memory Heaps

Avoid frequent allocations.

Instead:

- Allocate large memory pools
- Suballocate resources
- Reuse buffers where possible

Frequent allocation and freeing can lead to:

- Fragmentation
- Driver overhead
- Reduced GPU residency

---

## Memory Budget Tracking

Modern Vulkan renderers should utilise:

```cpp
VK_EXT_memory_budget
```

This helps prevent:

- VRAM oversubscription
- Paging
- Sudden performance drops

---

# 3. Descriptor Optimisation

Descriptor management is often one of the largest hidden CPU costs in Vulkan.

## Bad Approach

```text
Every Frame:
    Allocate Descriptor Set
    Update Descriptor Set
    Destroy Descriptor Set
```

## Better Approach

```text
Create Once
Reuse Forever
```

Use:

- Descriptor caches
- Descriptor pools
- Recycled descriptor sets

---

## Bindless Rendering

Modern renderers increasingly move toward:

- Descriptor indexing
- Bindless textures
- Material tables

Instead of:

```text
Object
 ↓
Descriptor Set
 ↓
Draw
```

Use:

```text
Object
 ↓
Material ID
 ↓
Global Material Table
 ↓
Texture Lookup
```

Benefits:

- Fewer descriptor updates
- Lower CPU overhead
- More scalable scenes

---

# 4. GPU-Driven Rendering

Modern engines minimise CPU intervention.

## Traditional Rendering

```text
CPU
 ├─ Visibility
 ├─ Draw Calls
 ├─ State Changes
 └─ Submission
```

## GPU Driven

```text
GPU
 ├─ Visibility
 ├─ Culling
 ├─ Draw Generation
 └─ Indirect Submission
```

Typical techniques:

- MultiDrawIndirect
- GPU culling
- Mesh shaders
- Meshlets

---

# 5. Vulkan Ray Tracing Architecture

## BLAS & TLAS

Acceleration structures dominate ray tracing performance.

### BLAS

Bottom Level Acceleration Structure

Contains:

- Mesh geometry
- Triangle data

### TLAS

Top Level Acceleration Structure

Contains:

- Scene instances
- Object transforms

---

## Optimisation Rule

### Static Geometry

Build once.

```text
World Terrain
Buildings
Static Props
```

### Dynamic Geometry

Refit whenever possible.

```text
Players
Entities
Animated Objects
```

Refitting is far cheaper than rebuilding.

---

# 6. Shader Binding Table Optimisation

Shader Binding Tables determine:

- Which shaders execute
- Which materials are used
- Shader lookup behaviour

Poor organisation leads to:

- Cache misses
- Shader divergence
- Occupancy loss

Good practice:

- Group similar materials
- Group similar shaders
- Minimise permutations

---

# 7. Hybrid Rendering

Hybrid rendering currently offers the best quality/performance balance.

## Rasterisation Handles

- Terrain
- Opaque geometry
- Primary visibility
- Most scene rendering

## Ray Tracing Handles

- Shadows
- Reflections
- Ambient occlusion
- Global illumination

### Result

RTX-quality lighting at a fraction of the cost of full path tracing.

---

# 8. ReSTIR

## What Is ReSTIR?

ReSTIR stands for:

```text
Resampled Importance Sampling
```

The technique reuses lighting samples from:

- Previous frames
- Neighbouring pixels

Rather than generating new rays every time.

---

## Traditional Method

```text
1 Pixel
 ↓
1 Ray
 ↓
1 Lighting Sample
```

---

## ReSTIR

```text
1 Pixel
 ↓
1 Ray

+ Use Samples From:
    Nearby Pixels
    Previous Frames
```

This dramatically increases effective sample counts.

---

## Benefits

- Lower noise
- Higher quality GI
- Better reflections
- Fewer rays required

This technology powers modern systems such as:

- RTXDI
- ReSTIR GI
- ReSTIR PT

---

# 9. ReSTIR PT Enhanced

Recent NVIDIA research reports:

- 2–3× faster execution
- Lower visual error
- Lower numerical error
- Better robustness

Key improvements include:

- Improved spatial sample reuse
- Better reservoir sharing
- Reduced correlation artifacts
- Improved temporal stability

---

# 10. Path Guiding

Path guiding is becoming the next major advancement beyond ReSTIR.

Concept:

```text
Renderer learns where useful light paths occur.
```

Future rays are biased toward areas that contribute meaningful lighting.

Benefits:

- Lower variance
- Faster convergence
- Better GI quality

Many researchers consider this a major future direction for real-time path tracing.

---

# 11. Material & Shading Optimisation

Many engines have moved away from large shader counts.

## Avoid

- Huge shader permutation trees
- Excessive branching
- Material-specific shaders

---

## Prefer

```text
Material ID
 ↓
Material Table
 ↓
Bindless Texture Access
 ↓
Shared PBR Shader
```

Benefits:

- Smaller pipeline count
- Better cache utilisation
- Easier maintenance

---

# 12. Optimisation Priorities for a Modern Minecraft Vulkan Renderer

## Tier 1 (Highest Impact)

1. Frustum culling
2. Occlusion culling
3. GPU driven chunk rendering
4. Descriptor caching
5. Bindless textures
6. ReSTIR lighting
7. Temporal accumulation
8. Efficient chunk meshing

---

## Tier 2

1. Async compute
2. Ray queried shadows
3. Meshlets
4. TLAS refitting
5. Shader Execution Reordering (SER)

---

## Tier 3

1. BRDF micro-optimisations
2. Small ALU reductions
3. Minor shader instruction tuning

These generally provide much smaller gains than visibility and ray-count reductions.

---

# Key Takeaway

The most successful modern renderers focus on:

```text
Reduce work
Reuse information
Keep data local
Avoid unnecessary rays
```

The technologies delivering the largest real-world gains today are:

- ReSTIR
- RTXDI
- Temporal Reprojection
- Path Guiding
- Bindless Rendering
- GPU Driven Rendering
- Hybrid Rasterisation + Ray Tracing

For an RTX 50-series Vulkan renderer, these areas will generally provide significantly larger gains than traditional shader-level optimisation.