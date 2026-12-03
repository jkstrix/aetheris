// Aetheris's bridge from Java to NVIDIA's NGX library, for DLSS Super Resolution, DLSS Frame Generation and DLSS Ray
// Reconstruction on the mod's own Vulkan device.
//
// Every function here is a thin call into NGX for Vulkan, as NVIDIA's guides describe it: "guide" is the DLSS
// programming guide, "FG guide" the DLSS Frame Generation programming guide, "RR guide" the DLSS-RR integration guide,
// and the section each function follows is named beside it. Nothing is kept between calls except what NGX hands back:
// the parameter maps of one NGX instance, kept in a Context, feature handles, and a frame generation or ray
// reconstruction feature's own parameter map beside its handle. The Java side (gfx.vk.NgxBridge, gfx.vk.Ngx,
// gfx.vk.Dlss, gfx.vk.FrameGeneration and gfx.vk.RayReconstruction) owns all of them and says when each is let go of. NGX
// is not thread-safe (guide 5.2.4; FG guide 1, "General Usage"), and neither is this: the Java side calls it from one
// thread.
//
// Results are NGX's own result codes, handed back to Java as ints, which turns them into words for the player.

#include <jni.h>

#define WIN32_LEAN_AND_MEAN
#include <windows.h>

#include <string>
#include <vector>

// The Vulkan types the NGX headers use. Only the core header is needed: NGX takes handles, formats and one struct.
#include <vulkan/vulkan_core.h>

#include "nvsdk_ngx_vk.h"
#include "nvsdk_ngx_helpers.h"
#include "nvsdk_ngx_helpers_vk.h"
#include "nvsdk_ngx_helpers_dlssg_vk.h"
// Ray reconstruction's create and evaluate helpers and its parameters (RR guide 5.3, 5.4). Its optimal-settings and
// statistics helpers are in the Direct3D and CUDA headers only, so the two are written out below as NVIDIA's are.
#include "nvsdk_ngx_helpers_dlssd_vk.h"

#include <cfloat>
#include <cstring>

namespace {

// Bumped whenever a native method's signature or meaning changes, so that a Java side and a native library that do
// not belong together are told apart before anything is called. 4: ray reconstruction's methods added; those of DLSS
// and frame generation are as they were in 3.
constexpr jint ABI_VERSION = 4;

// What the Java side keeps for one frame generation feature: its handle, and the parameter map given only to it, as the
// FG guide asks of a program that runs more than one feature (FG guide 3, "Allocation").
struct GenerationFeature {
	NVSDK_NGX_Handle *handle;
	NVSDK_NGX_Parameter *parameters;
};

// What the Java side keeps for one ray reconstruction feature: as for frame generation, its handle and a parameter map
// of its own. DLSS's map is left alone: ray reconstruction's creation sets keys on the map it is given (the denoise mode,
// the roughness mode, hardware depth, the guide images) that DLSS's own feature has no business seeing.
struct ReconstructionFeature {
	NVSDK_NGX_Handle *handle;
	NVSDK_NGX_Parameter *parameters;
};

// What the Java side keeps for one NGX instance on one Vulkan device.
struct Context {
	VkDevice device;
	// Filled by NGX with what the system offers, and holding the optimal-settings and statistics callbacks (guide 5.2.6).
	NVSDK_NGX_Parameter *capabilities;
	// Empty to begin with: the parameters handed to feature creation and evaluation (guide 5.3, 5.4).
	NVSDK_NGX_Parameter *parameters;
};

// A Java string as a wide string, which is what Windows paths and NGX's data path are.
std::wstring wide(JNIEnv *env, jstring text) {
	if (text == nullptr)
		return std::wstring();
	const jchar *chars = env->GetStringChars(text, nullptr);
	std::wstring result(reinterpret_cast<const wchar_t *>(chars), env->GetStringLength(text));
	env->ReleaseStringChars(text, chars);
	return result;
}

// A Java string as plain bytes, for the project id and engine version, which are ASCII.
std::string narrow(JNIEnv *env, jstring text) {
	if (text == nullptr)
		return std::string();
	const char *chars = env->GetStringUTFChars(text, nullptr);
	std::string result(chars);
	env->ReleaseStringUTFChars(text, chars);
	return result;
}

void put(JNIEnv *env, jintArray into, jint index, jint value) {
	env->SetIntArrayRegion(into, index, 1, &value);
}

// How the mod names itself to NGX, and where NGX is to look and write: everything the initialisation and the
// discovery queries share (guide 2.3, 5.2, 5.2.1). Kept together so the strings outlive the structs that point at them.
struct Identity {
	std::string projectId, engineVersion;
	std::wstring dataPath, featurePath;
	const wchar_t *paths[1];
	NVSDK_NGX_FeatureCommonInfo common;
	NVSDK_NGX_FeatureDiscoveryInfo discovery;

	Identity(JNIEnv *env, jstring project, jstring version, jstring data, jstring feature, jint loggingLevel, jint featureId)
		: projectId(narrow(env, project)), engineVersion(narrow(env, version)), dataPath(wide(env, data)), featurePath(wide(env, feature)) {
		paths[0] = featurePath.c_str();
		common = {};
		// NGX looks for nvngx_dlss.dll and nvngx_dlssg.dll in these folders before the program's own (guide 4.2, 5.1; FG
		// guide 1, "Feature Dynamic Libraries")
		common.PathListInfo.Path = paths;
		common.PathListInfo.Length = 1;
		// no callback: NGX writes its log files into the data path, at this level or at what the registry sets (guide 3.19)
		common.LoggingInfo.LoggingCallback = nullptr;
		common.LoggingInfo.MinimumLoggingLevel = static_cast<NVSDK_NGX_Logging_Level>(loggingLevel);
		common.LoggingInfo.DisableOtherLoggingSinks = false;
		discovery = {};
		discovery.SDKVersion = NVSDK_NGX_Version_API;
		// the feature asked about: DLSS Super Resolution or DLSS Frame Generation (FG guide 4)
		discovery.FeatureID = static_cast<NVSDK_NGX_Feature>(featureId);
		// a project id with the custom engine type: the way in for an engine with no application id from NVIDIA (guide 2.3, 5.2.1)
		discovery.Identifier.IdentifierType = NVSDK_NGX_Application_Identifier_Type_Project_Id;
		discovery.Identifier.v.ProjectDesc.ProjectId = projectId.c_str();
		discovery.Identifier.v.ProjectDesc.EngineType = NVSDK_NGX_ENGINE_TYPE_CUSTOM;
		discovery.Identifier.v.ProjectDesc.EngineVersion = engineVersion.c_str();
		discovery.ApplicationDataPath = dataPath.c_str();
		discovery.FeatureInfo = &common;
	}
};

jobjectArray names(JNIEnv *env, uint32_t count, const VkExtensionProperties *properties) {
	jobjectArray result = env->NewObjectArray(static_cast<jsize>(count), env->FindClass("java/lang/String"), nullptr);
	for (uint32_t i = 0; i < count; i++) {
		jstring name = env->NewStringUTF(properties[i].extensionName);
		env->SetObjectArrayElement(result, static_cast<jsize>(i), name);
		env->DeleteLocalRef(name);
	}
	return result;
}

NVSDK_NGX_Resource_VK imageResource(VkImage image, VkImageView view, VkFormat format, jint width, jint height, VkImageAspectFlags aspect, bool readWrite) {
	VkImageSubresourceRange range = {};
	range.aspectMask = aspect;
	range.baseMipLevel = 0;
	range.levelCount = 1;
	range.baseArrayLayer = 0;
	range.layerCount = 1;
	return NVSDK_NGX_Create_ImageView_Resource_VK(view, image, range, format, static_cast<unsigned int>(width), static_cast<unsigned int>(height), readWrite);
}

} // namespace

extern "C" {

JNIEXPORT jint JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_abiVersion(JNIEnv *, jclass) {
	return ABI_VERSION;
}

// The instance extensions a feature needs, asked before the Vulkan instance exists (guide 2.3.1; FG guide, API
// reference, NVSDK_NGX_VULKAN_GetFeatureInstanceExtensionRequirements). Null on failure, with NGX's result in result[0].
JNIEXPORT jobjectArray JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_instanceExtensions(JNIEnv *env, jclass, jint featureId, jstring project,
	jstring version, jstring data, jstring feature, jintArray result) {
	Identity identity(env, project, version, data, feature, NVSDK_NGX_LOGGING_LEVEL_OFF, featureId);
	uint32_t count = 0;
	VkExtensionProperties *properties = nullptr;
	NVSDK_NGX_Result status = NVSDK_NGX_VULKAN_GetFeatureInstanceExtensionRequirements(&identity.discovery, &count, &properties);
	put(env, result, 0, status);
	if (NVSDK_NGX_FAILED(status))
		return nullptr;
	return names(env, count, properties);
}

// The device extensions a feature needs on this card, asked between making the instance and making the device (guide
// 2.3.1; FG guide, API reference, NVSDK_NGX_VULKAN_GetFeatureDeviceExtensionRequirements).
JNIEXPORT jobjectArray JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_deviceExtensions(JNIEnv *env, jclass, jint featureId, jlong instance,
	jlong physical, jstring project, jstring version, jstring data, jstring feature, jintArray result) {
	Identity identity(env, project, version, data, feature, NVSDK_NGX_LOGGING_LEVEL_OFF, featureId);
	uint32_t count = 0;
	VkExtensionProperties *properties = nullptr;
	NVSDK_NGX_Result status = NVSDK_NGX_VULKAN_GetFeatureDeviceExtensionRequirements(reinterpret_cast<VkInstance>(instance),
		reinterpret_cast<VkPhysicalDevice>(physical), &identity.discovery, &count, &properties);
	put(env, result, 0, status);
	if (NVSDK_NGX_FAILED(status))
		return nullptr;
	return names(env, count, properties);
}

// What the system says about a feature before NGX is started: result[0] NGX's result, result[1] the reasons it is not
// supported as a bit field (0 when it is), result[2] the oldest hardware architecture it runs on (guide 2.3; FG guide 4,
// "Querying Feature Requirements Before Initializing the NGX SDK").
JNIEXPORT void JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_featureRequirements(JNIEnv *env, jclass, jint featureId, jlong instance,
	jlong physical, jstring project, jstring version, jstring data, jstring feature, jintArray result) {
	Identity identity(env, project, version, data, feature, NVSDK_NGX_LOGGING_LEVEL_OFF, featureId);
	NVSDK_NGX_FeatureRequirement requirement = {};
	NVSDK_NGX_Result status = NVSDK_NGX_VULKAN_GetFeatureRequirements(reinterpret_cast<VkInstance>(instance), reinterpret_cast<VkPhysicalDevice>(physical),
		&identity.discovery, &requirement);
	put(env, result, 0, status);
	put(env, result, 1, static_cast<jint>(requirement.FeatureSupported));
	put(env, result, 2, static_cast<jint>(requirement.MinHWArchitecture));
}

// Starts NGX on a Vulkan device, identified by the mod's project id with the custom engine type (guide 5.2, 5.2.1),
// and allocates the two parameter maps. Returns the context, or 0 with NGX's result in result[0].
JNIEXPORT jlong JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_init(JNIEnv *env, jclass, jlong instance, jlong physical, jlong device,
	jlong getInstanceProcAddr, jlong getDeviceProcAddr, jstring project, jstring version, jstring data, jstring feature, jint loggingLevel, jintArray result) {
	Identity identity(env, project, version, data, feature, loggingLevel, NVSDK_NGX_Feature_SuperSampling);
	VkDevice vkDevice = reinterpret_cast<VkDevice>(device);
	NVSDK_NGX_Result status = NVSDK_NGX_VULKAN_Init_with_ProjectID(identity.projectId.c_str(), NVSDK_NGX_ENGINE_TYPE_CUSTOM, identity.engineVersion.c_str(),
		identity.dataPath.c_str(), reinterpret_cast<VkInstance>(instance), reinterpret_cast<VkPhysicalDevice>(physical), vkDevice,
		reinterpret_cast<PFN_vkGetInstanceProcAddr>(getInstanceProcAddr), reinterpret_cast<PFN_vkGetDeviceProcAddr>(getDeviceProcAddr), &identity.common,
		NVSDK_NGX_Version_API);
	put(env, result, 0, status);
	if (NVSDK_NGX_FAILED(status))
		return 0;
	Context *context = new Context{vkDevice, nullptr, nullptr};
	status = NVSDK_NGX_VULKAN_GetCapabilityParameters(&context->capabilities);
	if (NVSDK_NGX_SUCCEED(status))
		status = NVSDK_NGX_VULKAN_AllocateParameters(&context->parameters);
	if (NVSDK_NGX_FAILED(status)) {
		put(env, result, 0, status);
		if (context->capabilities != nullptr)
			NVSDK_NGX_VULKAN_DestroyParameters(context->capabilities);
		NVSDK_NGX_VULKAN_Shutdown1(vkDevice);
		delete context;
		return 0;
	}
	return reinterpret_cast<jlong>(context);
}

// Whether DLSS can run, as NGX reports it once started (guide 5.2.6): out[0] available, out[1] needs a newer driver,
// out[2] and out[3] the oldest driver it runs on, out[4] the feature's initialisation result (0 when NVIDIA has denied
// it to this application). Each value NGX would not give is -1.
JNIEXPORT void JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_capabilities(JNIEnv *env, jclass, jlong handle, jintArray out) {
	Context *context = reinterpret_cast<Context *>(handle);
	int available = -1, needsDriver = -1, initResult = -1;
	unsigned int major = 0, minor = 0;
	if (NVSDK_NGX_FAILED(context->capabilities->Get(NVSDK_NGX_Parameter_SuperSampling_Available, &available)))
		available = -1;
	if (NVSDK_NGX_FAILED(context->capabilities->Get(NVSDK_NGX_Parameter_SuperSampling_NeedsUpdatedDriver, &needsDriver)))
		needsDriver = -1;
	bool haveMajor = NVSDK_NGX_SUCCEED(context->capabilities->Get(NVSDK_NGX_Parameter_SuperSampling_MinDriverVersionMajor, &major));
	bool haveMinor = NVSDK_NGX_SUCCEED(context->capabilities->Get(NVSDK_NGX_Parameter_SuperSampling_MinDriverVersionMinor, &minor));
	if (NVSDK_NGX_FAILED(context->capabilities->Get(NVSDK_NGX_Parameter_SuperSampling_FeatureInitResult, &initResult)))
		initResult = -1;
	put(env, out, 0, available);
	put(env, out, 1, needsDriver);
	put(env, out, 2, haveMajor ? static_cast<jint>(major) : -1);
	put(env, out, 3, haveMinor ? static_cast<jint>(minor) : -1);
	put(env, out, 4, initResult);
}

// The render size DLSS wants for an output size and quality mode, with the range it accepts (guide 3.2.2, 5.2.8):
// out = optimal width, height, largest width, height, smallest width, height. A width of 0 means the mode is not
// offered for this output size.
JNIEXPORT jint JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_optimalSettings(JNIEnv *env, jclass, jlong handle, jint outWidth, jint outHeight,
	jint quality, jintArray out) {
	Context *context = reinterpret_cast<Context *>(handle);
	unsigned int width = 0, height = 0, maxWidth = 0, maxHeight = 0, minWidth = 0, minHeight = 0;
	float sharpness = 0.0f;
	NVSDK_NGX_Result status = NGX_DLSS_GET_OPTIMAL_SETTINGS(context->capabilities, static_cast<unsigned int>(outWidth), static_cast<unsigned int>(outHeight),
		static_cast<NVSDK_NGX_PerfQuality_Value>(quality), &width, &height, &maxWidth, &maxHeight, &minWidth, &minHeight, &sharpness);
	jint values[6] = {static_cast<jint>(width), static_cast<jint>(height), static_cast<jint>(maxWidth), static_cast<jint>(maxHeight),
		static_cast<jint>(minWidth), static_cast<jint>(minHeight)};
	env->SetIntArrayRegion(out, 0, 6, values);
	return status;
}

// Creates the DLSS feature, recording what it needs into a command buffer the caller submits (guide 5.3). Returns its
// handle, or 0 with NGX's result in result[0].
JNIEXPORT jlong JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_createFeature(JNIEnv *env, jclass, jlong handle, jlong commandBuffer, jint renderWidth,
	jint renderHeight, jint outWidth, jint outHeight, jint quality, jint flags, jintArray result) {
	Context *context = reinterpret_cast<Context *>(handle);
	NVSDK_NGX_DLSS_Create_Params create = {};
	create.Feature.InWidth = static_cast<unsigned int>(renderWidth);
	create.Feature.InHeight = static_cast<unsigned int>(renderHeight);
	create.Feature.InTargetWidth = static_cast<unsigned int>(outWidth);
	create.Feature.InTargetHeight = static_cast<unsigned int>(outHeight);
	create.Feature.InPerfQualityValue = static_cast<NVSDK_NGX_PerfQuality_Value>(quality);
	create.InFeatureCreateFlags = flags;
	create.InEnableOutputSubrects = false;
	NVSDK_NGX_Handle *feature = nullptr;
	// one GPU: the creation and visibility masks are both node 0 (guide 7)
	NVSDK_NGX_Result status = NGX_VULKAN_CREATE_DLSS_EXT1(context->device, reinterpret_cast<VkCommandBuffer>(commandBuffer), 1, 1, &feature,
		context->parameters, &create);
	put(env, result, 0, status);
	if (NVSDK_NGX_FAILED(status))
		return 0;
	return reinterpret_cast<jlong>(feature);
}

// Records one DLSS evaluation into a command buffer (guide 5.4, 5.4.1).
//
// handles: colour image, view, depth image, view, motion image, view, output image, view, exposure image, view, mask of
//          pixels to lean on the current colour at, image, view (exposure and mask 0 for none)
// ints:    colour format, width, height; depth format, width, height, aspect; motion format, width, height; output
//          format, width, height; exposure format; render width, render height; reset; mask format, width, height
// floats:  jitter x, jitter y (in render pixels), motion-vector scale x, y
JNIEXPORT jint JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_evaluate(JNIEnv *env, jclass, jlong handle, jlong feature, jlong commandBuffer,
	jlongArray handles, jintArray ints, jfloatArray floats) {
	Context *context = reinterpret_cast<Context *>(handle);
	jlong h[12];
	jint i[20];
	jfloat f[4];
	env->GetLongArrayRegion(handles, 0, 12, h);
	env->GetIntArrayRegion(ints, 0, 20, i);
	env->GetFloatArrayRegion(floats, 0, 4, f);

	// inputs are read, the output is written as a storage image (guide 3.4)
	NVSDK_NGX_Resource_VK colour = imageResource(reinterpret_cast<VkImage>(h[0]), reinterpret_cast<VkImageView>(h[1]), static_cast<VkFormat>(i[0]), i[1], i[2],
		VK_IMAGE_ASPECT_COLOR_BIT, false);
	NVSDK_NGX_Resource_VK depth = imageResource(reinterpret_cast<VkImage>(h[2]), reinterpret_cast<VkImageView>(h[3]), static_cast<VkFormat>(i[3]), i[4], i[5],
		static_cast<VkImageAspectFlags>(i[6]), false);
	NVSDK_NGX_Resource_VK motion = imageResource(reinterpret_cast<VkImage>(h[4]), reinterpret_cast<VkImageView>(h[5]), static_cast<VkFormat>(i[7]), i[8], i[9],
		VK_IMAGE_ASPECT_COLOR_BIT, false);
	NVSDK_NGX_Resource_VK output = imageResource(reinterpret_cast<VkImage>(h[6]), reinterpret_cast<VkImageView>(h[7]), static_cast<VkFormat>(i[10]), i[11], i[12],
		VK_IMAGE_ASPECT_COLOR_BIT, true);
	NVSDK_NGX_Resource_VK exposure = imageResource(reinterpret_cast<VkImage>(h[8]), reinterpret_cast<VkImageView>(h[9]), static_cast<VkFormat>(i[13]), 1, 1,
		VK_IMAGE_ASPECT_COLOR_BIT, false);
	NVSDK_NGX_Resource_VK bias = imageResource(reinterpret_cast<VkImage>(h[10]), reinterpret_cast<VkImageView>(h[11]), static_cast<VkFormat>(i[17]), i[18], i[19],
		VK_IMAGE_ASPECT_COLOR_BIT, false);

	NVSDK_NGX_VK_DLSS_Eval_Params eval = {};
	eval.Feature.pInColor = &colour;
	eval.Feature.pInOutput = &output;
	eval.pInDepth = &depth;
	eval.pInMotionVectors = &motion;
	eval.pInExposureTexture = h[8] != 0 ? &exposure : nullptr;
	// where to lean on this frame's colour rather than the history (guide 3.12, review VK9): the pixels whose motion is the
	// camera's only; none when not given
	eval.pInBiasCurrentColorMask = h[10] != 0 ? &bias : nullptr;
	// jitter in render pixels, in the same directions as motion vectors (guide 3.7.3)
	eval.InJitterOffsetX = f[0];
	eval.InJitterOffsetY = f[1];
	eval.InMVScaleX = f[2];
	eval.InMVScaleY = f[3];
	eval.InRenderSubrectDimensions.Width = static_cast<unsigned int>(i[14]);
	eval.InRenderSubrectDimensions.Height = static_cast<unsigned int>(i[15]);
	eval.InReset = i[16];
	return NGX_VULKAN_EVALUATE_DLSS_EXT(reinterpret_cast<VkCommandBuffer>(commandBuffer), reinterpret_cast<NVSDK_NGX_Handle *>(feature), context->parameters,
		&eval);
}

// Releases a feature. The caller has made sure the GPU has finished every evaluation of it (guide 5.5).
JNIEXPORT jint JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_releaseFeature(JNIEnv *, jclass, jlong, jlong feature) {
	return NVSDK_NGX_VULKAN_ReleaseFeature(reinterpret_cast<NVSDK_NGX_Handle *>(feature));
}

// What DLSS holds in video memory over all its features, and whether the library is NVIDIA's development build
// (guide 3.14): out = bytes, optimisation level, development branch. Returns NGX's result.
JNIEXPORT jint JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_stats(JNIEnv *env, jclass, jlong handle, jlongArray out) {
	Context *context = reinterpret_cast<Context *>(handle);
	unsigned long long bytes = 0;
	unsigned int optLevel = 0, devBranch = 0;
	NVSDK_NGX_Result status = NGX_DLSS_GET_STATS_2(context->capabilities, &bytes, &optLevel, &devBranch);
	jlong values[3] = {static_cast<jlong>(bytes), static_cast<jlong>(optLevel), static_cast<jlong>(devBranch)};
	env->SetLongArrayRegion(out, 0, 3, values);
	return status;
}

// Whether DLSS Frame Generation can run, as NGX reports it once started (FG guide 4, "Querying Feature Support After
// Initializing the NGX SDK" and "Checking for Multi-Frame Generation Support"; API reference, "Capability Parameters"):
// out[0] available, out[1] needs a newer driver, out[2] and out[3] the oldest driver it runs on, out[4] the feature's
// initialisation result, out[5] how many frames it can make between two drawn ones. Each value NGX would not give is -1.
// A capability map is allocated afresh for the asking (NVSDK_NGX_GetCapabilityParameters allocates a map "pre-populated
// with NGX capabilities"), so that NVIDIA's library put in its folder after NGX was started on the device is seen.
// Returns NGX's result for allocating the map.
JNIEXPORT jint JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_generationCapabilities(JNIEnv *env, jclass, jlong, jintArray out) {
	NVSDK_NGX_Parameter *capabilities = nullptr;
	NVSDK_NGX_Result status = NVSDK_NGX_VULKAN_GetCapabilityParameters(&capabilities);
	if (NVSDK_NGX_FAILED(status))
		return status;
	int available = -1, needsDriver = -1, initResult = -1;
	unsigned int major = 0, minor = 0, most = 0;
	if (NVSDK_NGX_FAILED(capabilities->Get(NVSDK_NGX_Parameter_FrameGeneration_Available, &available)))
		available = -1;
	if (NVSDK_NGX_FAILED(capabilities->Get(NVSDK_NGX_Parameter_FrameGeneration_NeedsUpdatedDriver, &needsDriver)))
		needsDriver = -1;
	bool haveMajor = NVSDK_NGX_SUCCEED(capabilities->Get(NVSDK_NGX_Parameter_FrameGeneration_MinDriverVersionMajor, &major));
	bool haveMinor = NVSDK_NGX_SUCCEED(capabilities->Get(NVSDK_NGX_Parameter_FrameGeneration_MinDriverVersionMinor, &minor));
	if (NVSDK_NGX_FAILED(capabilities->Get(NVSDK_NGX_Parameter_FrameGeneration_FeatureInitResult, &initResult)))
		initResult = -1;
	bool haveMost = NVSDK_NGX_SUCCEED(capabilities->Get(NVSDK_NGX_DLSSG_Parameter_MultiFrameCountMax, &most));
	NVSDK_NGX_VULKAN_DestroyParameters(capabilities);
	jint values[6] = {available, needsDriver, haveMajor ? static_cast<jint>(major) : -1, haveMinor ? static_cast<jint>(minor) : -1, initResult,
		haveMost ? static_cast<jint>(most) : -1};
	env->SetIntArrayRegion(out, 0, 6, values);
	return status;
}

// Creates a DLSS Frame Generation feature with a parameter map of its own, recording what it needs into a command buffer
// the caller submits (FG guide 5, "Creating the Feature"; API reference, NGX_CREATE_DLSSG). The backbuffer's size and
// format are given to the helper; the render size of the depth and motion vectors is set on the map beside them, since
// the helper does not set it and "your depth and motion vector resources must match the Render Width and Height
// specified during feature creation" (API reference, NVSDK_NGX_DLSSG_Parameter_InternalWidth). Returns the feature, or 0
// with NGX's result in result[0].
JNIEXPORT jlong JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_generationCreate(JNIEnv *env, jclass, jlong, jlong commandBuffer, jint width,
	jint height, jint backbufferFormat, jint renderWidth, jint renderHeight, jintArray result) {
	NVSDK_NGX_Parameter *parameters = nullptr;
	NVSDK_NGX_Result status = NVSDK_NGX_VULKAN_AllocateParameters(&parameters);
	if (NVSDK_NGX_FAILED(status)) {
		put(env, result, 0, status);
		return 0;
	}
	NVSDK_NGX_Parameter_SetUI(parameters, NVSDK_NGX_DLSSG_Parameter_InternalWidth, static_cast<unsigned int>(renderWidth));
	NVSDK_NGX_Parameter_SetUI(parameters, NVSDK_NGX_DLSSG_Parameter_InternalHeight, static_cast<unsigned int>(renderHeight));
	NVSDK_NGX_Parameter_SetUI(parameters, NVSDK_NGX_DLSSG_Parameter_DynamicResolution, 0);
	NVSDK_NGX_DLSSG_Create_Params create = {};
	create.Width = static_cast<unsigned int>(width);
	create.Height = static_cast<unsigned int>(height);
	create.NativeBackbufferFormat = static_cast<unsigned int>(backbufferFormat);
	create.RenderWidth = static_cast<unsigned int>(renderWidth);
	create.RenderHeight = static_cast<unsigned int>(renderHeight);
	create.DynamicResolutionScaling = false;
	NVSDK_NGX_Handle *handle = nullptr;
	// one GPU: the node masks are 0, as the FG guide's API reference says of NGX_CREATE_DLSSG
	status = NGX_VK_CREATE_DLSSG(reinterpret_cast<VkCommandBuffer>(commandBuffer), 0, 0, &handle, parameters, &create);
	put(env, result, 0, status);
	if (NVSDK_NGX_FAILED(status)) {
		NVSDK_NGX_VULKAN_DestroyParameters(parameters);
		return 0;
	}
	return reinterpret_cast<jlong>(new GenerationFeature{handle, parameters});
}

// Records the making of one frame between the last drawn frame and this one (FG guide 6; API reference,
// NGX_EVALUATE_DLSSG and NVSDK_NGX_DLSSG_Opt_Eval_Params).
//
// handles: backbuffer image, view; depth image, view; motion image, view; HUD-less image, view; generated (output)
//          image, view; real (output) image, view; the buffer told whether interpolation was left out (0 for none)
// ints:    backbuffer format, width, height; depth format, width, height; motion format, width, height; HUD-less
//          format, width, height; generated format, width, height; real format, width, height; that buffer's size in
//          bytes; reset; depth inverted; camera motion included; not rendering game frames
// floats:  camera view to clip, clip to camera view, clip to previous clip, previous clip to clip (16 each, in the order
//          NGX reads a float[4][4]); jitter x, y; motion vector scale x, y; camera position, up, right, forward (3 each);
//          near, far, vertical field of view in radians, aspect ratio
JNIEXPORT jint JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_generationEvaluate(JNIEnv *env, jclass, jlong, jlong feature, jlong commandBuffer,
	jlongArray handles, jintArray ints, jfloatArray floats) {
	GenerationFeature *generation = reinterpret_cast<GenerationFeature *>(feature);
	jlong h[13];
	jint i[23];
	jfloat f[84];
	env->GetLongArrayRegion(handles, 0, 13, h);
	env->GetIntArrayRegion(ints, 0, 23, i);
	env->GetFloatArrayRegion(floats, 0, 84, f);

	// inputs are read, outputs written as storage images (FG guide 6, "Required Inputs" and "Output Resources")
	NVSDK_NGX_Resource_VK backbuffer = imageResource(reinterpret_cast<VkImage>(h[0]), reinterpret_cast<VkImageView>(h[1]), static_cast<VkFormat>(i[0]), i[1], i[2],
		VK_IMAGE_ASPECT_COLOR_BIT, false);
	NVSDK_NGX_Resource_VK depth = imageResource(reinterpret_cast<VkImage>(h[2]), reinterpret_cast<VkImageView>(h[3]), static_cast<VkFormat>(i[3]), i[4], i[5],
		VK_IMAGE_ASPECT_COLOR_BIT, false);
	NVSDK_NGX_Resource_VK motion = imageResource(reinterpret_cast<VkImage>(h[4]), reinterpret_cast<VkImageView>(h[5]), static_cast<VkFormat>(i[6]), i[7], i[8],
		VK_IMAGE_ASPECT_COLOR_BIT, false);
	NVSDK_NGX_Resource_VK hudless = imageResource(reinterpret_cast<VkImage>(h[6]), reinterpret_cast<VkImageView>(h[7]), static_cast<VkFormat>(i[9]), i[10], i[11],
		VK_IMAGE_ASPECT_COLOR_BIT, false);
	NVSDK_NGX_Resource_VK generated = imageResource(reinterpret_cast<VkImage>(h[8]), reinterpret_cast<VkImageView>(h[9]), static_cast<VkFormat>(i[12]), i[13], i[14],
		VK_IMAGE_ASPECT_COLOR_BIT, true);
	NVSDK_NGX_Resource_VK real = imageResource(reinterpret_cast<VkImage>(h[10]), reinterpret_cast<VkImageView>(h[11]), static_cast<VkFormat>(i[15]), i[16], i[17],
		VK_IMAGE_ASPECT_COLOR_BIT, true);
	NVSDK_NGX_Resource_VK leftOut = NVSDK_NGX_Create_Buffer_Resource_VK(reinterpret_cast<VkBuffer>(h[12]), static_cast<unsigned int>(i[18]), true);

	NVSDK_NGX_VK_DLSSG_Eval_Params eval = {};
	eval.pBackbuffer = &backbuffer;
	eval.pDepth = &depth;
	eval.pMVecs = &motion;
	eval.pHudless = h[6] != 0 ? &hudless : nullptr;
	eval.pOutputInterpFrame = &generated;
	eval.pOutputRealFrame = h[10] != 0 ? &real : nullptr;
	eval.pOutputDisableInterpolation = h[12] != 0 ? &leftOut : nullptr;

	NVSDK_NGX_DLSSG_Opt_Eval_Params opt = {};
	// one frame between each two drawn ones (FG guide 6: both must be 1 for single-frame generation)
	opt.multiFrameCount = 1;
	opt.multiFrameIndex = 1;
	std::memcpy(opt.cameraViewToClip, f, sizeof opt.cameraViewToClip);
	std::memcpy(opt.clipToCameraView, f + 16, sizeof opt.clipToCameraView);
	std::memcpy(opt.clipToPrevClip, f + 32, sizeof opt.clipToPrevClip);
	std::memcpy(opt.prevClipToClip, f + 48, sizeof opt.prevClipToClip);
	// no lens distortion: the helper hands NGX this matrix whatever, so it is the identity, not left at zero
	std::memset(opt.clipToLensClip, 0, sizeof opt.clipToLensClip);
	for (int d = 0; d < 4; d++)
		opt.clipToLensClip[d][d] = 1.0f;
	opt.jitterOffset[0] = f[64];
	opt.jitterOffset[1] = f[65];
	opt.mvecScale[0] = f[66];
	opt.mvecScale[1] = f[67];
	for (int c = 0; c < 3; c++) {
		opt.cameraPos[c] = f[68 + c];
		opt.cameraUp[c] = f[71 + c];
		opt.cameraRight[c] = f[74 + c];
		opt.cameraFwd[c] = f[77 + c];
	}
	opt.cameraNear = f[80];
	opt.cameraFar = f[81];
	opt.cameraFOV = f[82];
	opt.cameraAspectRatio = f[83];
	opt.colorBuffersHDR = false;
	opt.reset = i[19] != 0;
	opt.depthInverted = i[20] != 0;
	opt.cameraMotionIncluded = i[21] != 0;
	opt.notRenderingGameFrames = i[22] != 0;
	opt.orthoProjection = false;
	// The value that marks a motion vector as missing: none of the engine's is, and 0 is a real motion (standing still),
	// so it is the largest float, which no motion vector ever is. The guide does not say what 0 would mean here.
	opt.motionVectorsInvalidValue = FLT_MAX;
	opt.motionVectorsDilated = false;
	opt.menuDetectionEnabled = false;
	return NGX_VK_EVALUATE_DLSSG(reinterpret_cast<VkCommandBuffer>(commandBuffer), generation->handle, generation->parameters, &eval, &opt);
}

// Releases a frame generation feature and its parameter map. The caller has made sure the GPU has finished every
// evaluation of it (FG guide 5, "Destroying the Feature").
JNIEXPORT jint JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_generationRelease(JNIEnv *, jclass, jlong, jlong feature) {
	GenerationFeature *generation = reinterpret_cast<GenerationFeature *>(feature);
	NVSDK_NGX_Result status = NVSDK_NGX_VULKAN_ReleaseFeature(generation->handle);
	NVSDK_NGX_VULKAN_DestroyParameters(generation->parameters);
	delete generation;
	return status;
}

// Whether DLSS Ray Reconstruction can run, as NGX reports it once started (RR guide 2.1, which sends the reader to the
// DLSS guide's 5.2.6 with NVSDK_NGX_Parameter_SuperSamplingDenoising_* in place of SuperSampling_*): out[0] available,
// out[1] needs a newer driver, out[2] and out[3] the oldest driver it runs on, out[4] the feature's initialisation result.
// Each value NGX would not give is -1. Asked on a capability map allocated afresh for the asking, as frame generation's
// are, so that DLSS's own map is not touched. Returns NGX's result for allocating the map.
JNIEXPORT jint JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_reconstructionCapabilities(JNIEnv *env, jclass, jlong, jintArray out) {
	NVSDK_NGX_Parameter *capabilities = nullptr;
	NVSDK_NGX_Result status = NVSDK_NGX_VULKAN_GetCapabilityParameters(&capabilities);
	if (NVSDK_NGX_FAILED(status))
		return status;
	int available = -1, needsDriver = -1, initResult = -1;
	unsigned int major = 0, minor = 0;
	if (NVSDK_NGX_FAILED(capabilities->Get(NVSDK_NGX_Parameter_SuperSamplingDenoising_Available, &available)))
		available = -1;
	if (NVSDK_NGX_FAILED(capabilities->Get(NVSDK_NGX_Parameter_SuperSamplingDenoising_NeedsUpdatedDriver, &needsDriver)))
		needsDriver = -1;
	bool haveMajor = NVSDK_NGX_SUCCEED(capabilities->Get(NVSDK_NGX_Parameter_SuperSamplingDenoising_MinDriverVersionMajor, &major));
	bool haveMinor = NVSDK_NGX_SUCCEED(capabilities->Get(NVSDK_NGX_Parameter_SuperSamplingDenoising_MinDriverVersionMinor, &minor));
	if (NVSDK_NGX_FAILED(capabilities->Get(NVSDK_NGX_Parameter_SuperSamplingDenoising_FeatureInitResult, &initResult)))
		initResult = -1;
	NVSDK_NGX_VULKAN_DestroyParameters(capabilities);
	jint values[5] = {available, needsDriver, haveMajor ? static_cast<jint>(major) : -1, haveMinor ? static_cast<jint>(minor) : -1, initResult};
	env->SetIntArrayRegion(out, 0, 5, values);
	return status;
}

// The render size ray reconstruction wants for an output size and quality mode, with the range it accepts (RR guide 5.5,
// DLSS guide 5.2.8): out = optimal width, height, largest width, height, smallest width, height; a width of 0 means the
// mode is not offered. NGX_DLSSD_GET_OPTIMAL_SETTINGS as NVIDIA's Direct3D header writes it (the Vulkan header has none):
// the callback NGX left on a capability map, called with the size and mode, its answers read back. The sharpness it also
// gives is ignored, as the RR guide says it must be. On a map allocated afresh, as above.
JNIEXPORT jint JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_reconstructionOptimalSettings(JNIEnv *env, jclass, jlong, jint outWidth, jint outHeight,
	jint quality, jintArray out) {
	NVSDK_NGX_Parameter *capabilities = nullptr;
	NVSDK_NGX_Result status = NVSDK_NGX_VULKAN_GetCapabilityParameters(&capabilities);
	if (NVSDK_NGX_FAILED(status))
		return status;
	unsigned int width = 0, height = 0, maxWidth = 0, maxHeight = 0, minWidth = 0, minHeight = 0;
	void *callback = nullptr;
	NVSDK_NGX_Parameter_GetVoidPointer(capabilities, NVSDK_NGX_Parameter_DLSSDOptimalSettingsCallback, &callback);
	if (callback == nullptr) {
		// (NVIDIA's helper: the library in use is too old for the query, or does not offer ray reconstruction at all)
		status = NVSDK_NGX_Result_FAIL_OutOfDate;
	} else {
		NVSDK_NGX_Parameter_SetUI(capabilities, NVSDK_NGX_Parameter_Width, static_cast<unsigned int>(outWidth));
		NVSDK_NGX_Parameter_SetUI(capabilities, NVSDK_NGX_Parameter_Height, static_cast<unsigned int>(outHeight));
		NVSDK_NGX_Parameter_SetI(capabilities, NVSDK_NGX_Parameter_PerfQualityValue, quality);
		// (NVIDIA's helper: "Some older DLSS dlls still expect this value to be set")
		NVSDK_NGX_Parameter_SetI(capabilities, NVSDK_NGX_Parameter_RTXValue, 0);
		status = reinterpret_cast<PFN_NVSDK_NGX_DLSS_GetOptimalSettingsCallback>(callback)(capabilities);
		if (NVSDK_NGX_SUCCEED(status)) {
			NVSDK_NGX_Parameter_GetUI(capabilities, NVSDK_NGX_Parameter_OutWidth, &width);
			NVSDK_NGX_Parameter_GetUI(capabilities, NVSDK_NGX_Parameter_OutHeight, &height);
			// (an older library may give no range: then it is the optimal size alone, as NVIDIA's helper takes it)
			maxWidth = minWidth = width;
			maxHeight = minHeight = height;
			NVSDK_NGX_Parameter_GetUI(capabilities, NVSDK_NGX_Parameter_DLSS_Get_Dynamic_Max_Render_Width, &maxWidth);
			NVSDK_NGX_Parameter_GetUI(capabilities, NVSDK_NGX_Parameter_DLSS_Get_Dynamic_Max_Render_Height, &maxHeight);
			NVSDK_NGX_Parameter_GetUI(capabilities, NVSDK_NGX_Parameter_DLSS_Get_Dynamic_Min_Render_Width, &minWidth);
			NVSDK_NGX_Parameter_GetUI(capabilities, NVSDK_NGX_Parameter_DLSS_Get_Dynamic_Min_Render_Height, &minHeight);
		}
	}
	NVSDK_NGX_VULKAN_DestroyParameters(capabilities);
	jint values[6] = {static_cast<jint>(width), static_cast<jint>(height), static_cast<jint>(maxWidth), static_cast<jint>(maxHeight),
		static_cast<jint>(minWidth), static_cast<jint>(minHeight)};
	env->SetIntArrayRegion(out, 0, 6, values);
	return status;
}

// What ray reconstruction holds in video memory, and whether the library is NVIDIA's development build (RR guide 3.9,
// DLSS guide 3.14): out = bytes, optimisation level, development branch. NGX_DLSSD_GET_STATS_2 as NVIDIA's Direct3D
// header writes it, on a map allocated afresh. Returns NGX's result.
JNIEXPORT jint JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_reconstructionStats(JNIEnv *env, jclass, jlong, jlongArray out) {
	NVSDK_NGX_Parameter *capabilities = nullptr;
	NVSDK_NGX_Result status = NVSDK_NGX_VULKAN_GetCapabilityParameters(&capabilities);
	if (NVSDK_NGX_FAILED(status))
		return status;
	unsigned long long bytes = 0;
	unsigned int optLevel = 0, devBranch = 0;
	void *callback = nullptr;
	NVSDK_NGX_Parameter_GetVoidPointer(capabilities, NVSDK_NGX_Parameter_DLSSDGetStatsCallback, &callback);
	if (callback == nullptr) {
		status = NVSDK_NGX_Result_FAIL_OutOfDate;
	} else {
		status = reinterpret_cast<PFN_NVSDK_NGX_DLSS_GetStatsCallback>(callback)(capabilities);
		if (NVSDK_NGX_SUCCEED(status)) {
			NVSDK_NGX_Parameter_GetULL(capabilities, NVSDK_NGX_Parameter_SizeInBytes, &bytes);
			NVSDK_NGX_Parameter_GetUI(capabilities, NVSDK_NGX_EParameter_OptLevel, &optLevel);
			NVSDK_NGX_Parameter_GetUI(capabilities, NVSDK_NGX_EParameter_IsDevSnippetBranch, &devBranch);
		}
	}
	NVSDK_NGX_VULKAN_DestroyParameters(capabilities);
	jlong values[3] = {static_cast<jlong>(bytes), static_cast<jlong>(optLevel), static_cast<jlong>(devBranch)};
	env->SetLongArrayRegion(out, 0, 3, values);
	return status;
}

// Creates a DLSS Ray Reconstruction feature with a parameter map of its own, recording what it needs into a command
// buffer the caller submits (RR guide 5.3; NGX_VULKAN_CREATE_DLSSD_EXT1). The denoise mode is the one NVIDIA supports,
// DLUnified (the helper sets it whatever it is given). roughnessPacked: 1 when roughness is read from the normals' alpha
// (NVSDK_NGX_DLSS_Roughness_Mode_Packed, RR guide 3.4.4), 0 when it is an image of its own. hardwareDepth: 1 when depth is
// the depth buffer's (NVSDK_NGX_DLSS_Depth_Type_HW), 0 for linear depth (RR guide 3.4.7). Returns the feature, or 0 with
// NGX's result in result[0].
JNIEXPORT jlong JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_reconstructionCreate(JNIEnv *env, jclass, jlong handle, jlong commandBuffer,
	jint renderWidth, jint renderHeight, jint outWidth, jint outHeight, jint quality, jint flags, jint roughnessPacked, jint hardwareDepth, jintArray result) {
	Context *context = reinterpret_cast<Context *>(handle);
	NVSDK_NGX_Parameter *parameters = nullptr;
	NVSDK_NGX_Result status = NVSDK_NGX_VULKAN_AllocateParameters(&parameters);
	if (NVSDK_NGX_FAILED(status)) {
		put(env, result, 0, status);
		return 0;
	}
	NVSDK_NGX_DLSSD_Create_Params create = {};
	create.InDenoiseMode = NVSDK_NGX_DLSS_Denoise_Mode_DLUnified;
	create.InRoughnessMode = roughnessPacked != 0 ? NVSDK_NGX_DLSS_Roughness_Mode_Packed : NVSDK_NGX_DLSS_Roughness_Mode_Unpacked;
	create.InUseHWDepth = hardwareDepth != 0 ? NVSDK_NGX_DLSS_Depth_Type_HW : NVSDK_NGX_DLSS_Depth_Type_Linear;
	create.InWidth = static_cast<unsigned int>(renderWidth);
	create.InHeight = static_cast<unsigned int>(renderHeight);
	create.InTargetWidth = static_cast<unsigned int>(outWidth);
	create.InTargetHeight = static_cast<unsigned int>(outHeight);
	create.InPerfQualityValue = static_cast<NVSDK_NGX_PerfQuality_Value>(quality);
	create.InFeatureCreateFlags = flags;
	create.InEnableOutputSubrects = false;
	NVSDK_NGX_Handle *feature = nullptr;
	// one GPU: the creation and visibility masks are both node 0, as for DLSS (guide 7)
	status = NGX_VULKAN_CREATE_DLSSD_EXT1(context->device, reinterpret_cast<VkCommandBuffer>(commandBuffer), 1, 1, &feature, parameters, &create);
	put(env, result, 0, status);
	if (NVSDK_NGX_FAILED(status)) {
		NVSDK_NGX_VULKAN_DestroyParameters(parameters);
		return 0;
	}
	return reinterpret_cast<jlong>(new ReconstructionFeature{feature, parameters});
}

// Records one ray reconstruction evaluation into a command buffer (RR guide 5.4, 3.4; NGX_VULKAN_EVALUATE_DLSSD_EXT).
//
// handles: colour image, view; depth image, view; motion image, view; output image, view; diffuse albedo image, view;
//          specular albedo image, view; normals image, view; roughness image, view (0 when it is in the normals' alpha);
//          specular hit distance image, view (0 for none); specular motion vectors image, view (0 for none)
// ints:    each of those ten images' format, width, height, in the same order (0 for one not given); depth aspect;
//          render width, render height; reset
// floats:  jitter x, jitter y (in render pixels); motion-vector scale x, y; the time since the last frame in
//          milliseconds (0 when not known); world to view, view to clip (16 each, row-major for a row vector on the left,
//          RR guide 3.4.9)
JNIEXPORT jint JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_reconstructionEvaluate(JNIEnv *env, jclass, jlong, jlong feature, jlong commandBuffer,
	jlongArray handles, jintArray ints, jfloatArray floats) {
	ReconstructionFeature *reconstruction = reinterpret_cast<ReconstructionFeature *>(feature);
	jlong h[20];
	jint i[34];
	jfloat f[37];
	env->GetLongArrayRegion(handles, 0, 20, h);
	env->GetIntArrayRegion(ints, 0, 34, i);
	env->GetFloatArrayRegion(floats, 0, 37, f);

	// inputs are read, the output is written as a storage image (guide 3.4); depth with the aspect it was given
	NVSDK_NGX_Resource_VK resources[10];
	for (int k = 0; k < 10; k++)
		resources[k] = imageResource(reinterpret_cast<VkImage>(h[2 * k]), reinterpret_cast<VkImageView>(h[2 * k + 1]), static_cast<VkFormat>(i[3 * k]), i[3 * k + 1],
			i[3 * k + 2], k == 1 ? static_cast<VkImageAspectFlags>(i[30]) : VK_IMAGE_ASPECT_COLOR_BIT, k == 3);
	auto given = [&](int k) { return h[2 * k] != 0 ? &resources[k] : nullptr; };
	// (copied: NGX is handed pointers to them, which must stay good until the evaluation is recorded)
	float worldToView[16], viewToClip[16];
	std::memcpy(worldToView, f + 5, sizeof worldToView);
	std::memcpy(viewToClip, f + 21, sizeof viewToClip);

	NVSDK_NGX_VK_DLSSD_Eval_Params eval = {};
	eval.pInColor = &resources[0];
	eval.pInDepth = &resources[1];
	eval.pInMotionVectors = &resources[2];
	eval.pInOutput = &resources[3];
	eval.pInDiffuseAlbedo = &resources[4];
	eval.pInSpecularAlbedo = &resources[5];
	eval.pInNormals = &resources[6];
	eval.pInRoughness = given(7);
	eval.pInSpecularHitDistance = given(8);
	eval.pInMotionVectorsReflections = given(9);
	eval.pInWorldToViewMatrix = worldToView;
	eval.pInViewToClipMatrix = viewToClip;
	// jitter in render pixels, in the same directions as motion vectors (RR guide 3.6, DLSS guide 3.7.3)
	eval.InJitterOffsetX = f[0];
	eval.InJitterOffsetY = f[1];
	eval.InMVScaleX = f[2];
	eval.InMVScaleY = f[3];
	eval.InFrameTimeDeltaInMsec = f[4];
	eval.InRenderSubrectDimensions.Width = static_cast<unsigned int>(i[31]);
	eval.InRenderSubrectDimensions.Height = static_cast<unsigned int>(i[32]);
	eval.InReset = i[33];
	// no exposure image: exposure, automatic exposure and sharpening are not supported by ray reconstruction (RR guide 3.7)
	return NGX_VULKAN_EVALUATE_DLSSD_EXT(reinterpret_cast<VkCommandBuffer>(commandBuffer), reconstruction->handle, reconstruction->parameters, &eval);
}

// Releases a ray reconstruction feature and its parameter map. The caller has made sure the GPU has finished every
// evaluation of it (guide 5.5, to which RR guide 5.6 sends the reader).
JNIEXPORT jint JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_reconstructionRelease(JNIEnv *, jclass, jlong, jlong feature) {
	ReconstructionFeature *reconstruction = reinterpret_cast<ReconstructionFeature *>(feature);
	NVSDK_NGX_Result status = NVSDK_NGX_VULKAN_ReleaseFeature(reconstruction->handle);
	NVSDK_NGX_VULKAN_DestroyParameters(reconstruction->parameters);
	delete reconstruction;
	return status;
}

// Lets go of the parameter maps and shuts NGX down on this device, once every feature is released (guide 5.6, 5.7).
JNIEXPORT jint JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_shutdown(JNIEnv *, jclass, jlong handle) {
	Context *context = reinterpret_cast<Context *>(handle);
	NVSDK_NGX_VULKAN_DestroyParameters(context->parameters);
	NVSDK_NGX_VULKAN_DestroyParameters(context->capabilities);
	NVSDK_NGX_Result status = NVSDK_NGX_VULKAN_Shutdown1(context->device);
	delete context;
	return status;
}

// NGX's own words for a result, for the log (the guide calls it a debugging aid, not for official use: guide 5.2).
JNIEXPORT jstring JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_resultText(JNIEnv *env, jclass, jint result) {
	const wchar_t *text = GetNGXResultAsString(static_cast<NVSDK_NGX_Result>(result));
	if (text == nullptr)
		return nullptr;
	return env->NewString(reinterpret_cast<const jchar *>(text), static_cast<jsize>(wcslen(text)));
}

// The file version written into a Windows library's version resource, as "a.b.c.d", or null when it has none: how
// the version of nvngx_dlss.dll is told, NGX having no query for it.
JNIEXPORT jstring JNICALL Java_com_comedymonkey_aetheris_gfx_vk_NgxBridge_fileVersion(JNIEnv *env, jclass, jstring path) {
	std::wstring file = wide(env, path);
	DWORD ignored = 0;
	DWORD size = GetFileVersionInfoSizeW(file.c_str(), &ignored);
	if (size == 0)
		return nullptr;
	std::vector<unsigned char> data(size);
	if (!GetFileVersionInfoW(file.c_str(), 0, size, data.data()))
		return nullptr;
	VS_FIXEDFILEINFO *info = nullptr;
	UINT length = 0;
	if (!VerQueryValueW(data.data(), L"\\", reinterpret_cast<void **>(&info), &length) || info == nullptr)
		return nullptr;
	wchar_t text[64];
	swprintf(text, 64, L"%u.%u.%u.%u", HIWORD(info->dwFileVersionMS), LOWORD(info->dwFileVersionMS), HIWORD(info->dwFileVersionLS),
		LOWORD(info->dwFileVersionLS));
	return env->NewString(reinterpret_cast<const jchar *>(text), static_cast<jsize>(wcslen(text)));
}

} // extern "C"
