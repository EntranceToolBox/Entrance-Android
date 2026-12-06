#include <jni.h>
#include <node.h>
#include <cstring>
#include <vector>

extern "C" JNIEXPORT jint JNICALL
Java_dev_entrance_android_NodeService_runNode(JNIEnv* env, jclass, jobjectArray arguments) {
    const jsize count = env->GetArrayLength(arguments);
    std::vector<char> storage;
    std::vector<size_t> offsets;
    offsets.reserve(count);

    for (jsize index = 0; index < count; ++index) {
        jstring argument = static_cast<jstring>(env->GetObjectArrayElement(arguments, index));
        if (argument == nullptr) return 1;

        const char* value = env->GetStringUTFChars(argument, nullptr);
        if (value == nullptr) {
            env->DeleteLocalRef(argument);
            return 1;
        }
        offsets.push_back(storage.size());
        storage.insert(storage.end(), value, value + std::strlen(value) + 1);
        env->ReleaseStringUTFChars(argument, value);
        env->DeleteLocalRef(argument);
    }

    std::vector<char*> argv;
    argv.reserve(count + 1);
    for (size_t offset : offsets) argv.push_back(storage.data() + offset);
    argv.push_back(nullptr);

    return node::Start(count, argv.data());
}
