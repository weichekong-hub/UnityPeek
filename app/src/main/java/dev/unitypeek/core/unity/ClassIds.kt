package dev.unitypeek.core.unity

/** Unity ClassID 名称表（覆盖 AssetBundle 里常见的资源类型） */
object ClassIds {

    const val TEXTURE2D = 28
    const val TEXTASSET = 49
    const val AUDIOCLIP = 82
    const val MESH = 43
    const val FONT = 128
    const val SPRITE = 213
    const val MATERIAL = 21
    const val SHADER = 48
    const val MONOBEHAVIOUR = 114
    const val ANIMATIONCLIP = 74

    private val NAMES = mapOf(
        1 to "GameObject",
        2 to "Component",
        4 to "Transform",
        20 to "Camera",
        21 to "Material",
        23 to "MeshRenderer",
        25 to "Renderer",
        26 to "Texture",
        27 to "Texture",
        28 to "Texture2D",
        29 to "GraphicsSettings",
        33 to "MeshFilter",
        43 to "Mesh",
        47 to "RenderTexture",
        48 to "Shader",
        49 to "TextAsset",
        54 to "Cubemap",
        56 to "Font",
        60 to "Cubemap",
        64 to "MeshCollider",
        65 to "BoxCollider",
        74 to "AnimationClip",
        81 to "AudioSource",
        82 to "AudioClip",
        83 to "RenderTexture",
        84 to "Renderer",
        89 to "Cubemap",
        90 to "Avatar",
        91 to "AnimatorController",
        93 to "RuntimeAnimatorController",
        95 to "Animator",
        96 to "TrailRenderer",
        97 to "LineRenderer",
        102 to "TextMesh",
        104 to "RenderSettings",
        108 to "Light",
        111 to "Animation",
        114 to "MonoBehaviour",
        115 to "MonoScript",
        118 to "Prefab",
        119 to "PrefabInfo",
        120 to "ScriptableObject",
        128 to "Font",
        134 to "PhysicMaterial",
        136 to "Collider",
        137 to "SphereCollider",
        138 to "CapsuleCollider",
        142 to "AssetBundleManifest",
        143 to "CharacterController",
        144 to "MeshRenderer",
        145 to "RectTransform",
        146 to "Canvas",
        147 to "CanvasRenderer",
        148 to "CanvasGroup",
        150 to "SpriteAtlas",
        152 to "ShaderVariantCollection",
        153 to "SpriteMask",
        156 to "Terrain",
        157 to "TerrainData",
        158 to "LightProbes",
        184 to "VideoPlayer",
        196 to "GUILayer",
        198 to "ParticleSystem",
        199 to "ParticleSystemRenderer",
        213 to "Sprite",
        240 to "AudioMixerController",
        1101 to "AnimatorStateMachine",
        1102 to "AnimatorStateTransition",
        1107 to "AnimatorState",
    )

    fun name(classId: Int): String = NAMES[classId] ?: "Class#$classId"

    fun isTexture(classId: Int): Boolean =
        classId == 28 || classId == 117 || classId == 89 || classId == 60

    fun isAudio(classId: Int): Boolean = classId == AUDIOCLIP

    fun isMesh(classId: Int): Boolean = classId == MESH

    fun isFont(classId: Int): Boolean = classId == FONT

    fun isTextAsset(classId: Int): Boolean = classId == TEXTASSET

    fun isSprite(classId: Int): Boolean = classId == SPRITE
}