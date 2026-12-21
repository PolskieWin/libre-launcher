//
// Created by maks on 19.06.2023.
//

#define _GNU_SOURCE

#include <errno.h>
#include <linux/limits.h>
#include <stdbool.h>
#include <unistd.h>
#include <stdio.h>
#include <fcntl.h>
#include <stdlib.h>
#include <sched.h>
#include <string.h>
#include <pthread.h>
#include <jni.h>

static _Thread_local bool big_core_affine = false;

static cpu_set_t bigcore_affinity_set;
static bool has_affinity_set;
static pthread_once_t s_affinity_once = PTHREAD_ONCE_INIT;

#define FREQ_MAX 256
#define MAX_CORES 32

void bigcore_format_cpu_path(char* buffer, unsigned int cpu_core) {
    snprintf(buffer, PATH_MAX, "/sys/devices/system/cpu/cpu%i/cpufreq/cpuinfo_max_freq", cpu_core);
}

static void create_affinity_set() {
    char path_buffer[PATH_MAX];
    char freq_buffer[FREQ_MAX];
    char* discard;
    unsigned long core_freq[MAX_CORES];
    unsigned long max_freq = 0;
    unsigned long min_freq = ~0UL;
    unsigned int corecnt = 0;

    memset(core_freq, 0, sizeof(core_freq));

    while(corecnt < MAX_CORES) {
        bigcore_format_cpu_path(path_buffer, corecnt);
        int corefreqfd = open(path_buffer, O_RDONLY);
        if(corefreqfd != -1) {
            ssize_t read_count = read(corefreqfd, freq_buffer, FREQ_MAX - 1);
            close(corefreqfd);
            if (read_count > 0) {
                freq_buffer[read_count] = 0;
                unsigned long freq = strtoul(freq_buffer, &discard, 10);
                core_freq[corecnt] = freq;
                if(freq > max_freq) max_freq = freq;
                if(freq > 0 && freq < min_freq) min_freq = freq;
            }
        }else{
            break;
        }
        corecnt++;
    }

    CPU_ZERO(&bigcore_affinity_set);
    unsigned int set_count = 0;

    // Select Prime + Big cores:
    // - On >= 4-tier SoCs (e.g. Exynos 2400 1+2+3+4, Snapdragon 8 Gen 3 1+3+2+2),
    //   use the top 2 tiers so the Render thread avoids slower mid cores.
    // - On 2/3-tier SoCs (e.g. 1+3+4, 2+6, 4+4), keep all cores strictly above min_freq.
    if (min_freq != ~0UL && max_freq > min_freq) {
        unsigned long tiers[MAX_CORES];
        unsigned int tier_count = 0;
        memset(tiers, 0, sizeof(tiers));
        for(unsigned int i = 0; i < corecnt; i++) {
            unsigned long f = core_freq[i];
            if (f == 0) continue;
            bool exists = false;
            for (unsigned int t = 0; t < tier_count; t++) {
                if (tiers[t] == f) {
                    exists = true;
                    break;
                }
            }
            if (!exists && tier_count < MAX_CORES) {
                tiers[tier_count++] = f;
            }
        }
        for (unsigned int i = 1; i < tier_count; i++) {
            unsigned long key = tiers[i];
            int j = (int)i - 1;
            while (j >= 0 && tiers[j] < key) {
                tiers[j + 1] = tiers[j];
                j--;
            }
            tiers[j + 1] = key;
        }
        unsigned long floor_freq = (tier_count >= 4) ? tiers[1] : (min_freq + 1);
        for(unsigned int i = 0; i < corecnt; i++) {
            if(core_freq[i] >= floor_freq) {
                CPU_SET(i, &bigcore_affinity_set);
                set_count++;
            }
        }
    }

    if(set_count == 0 && corecnt > 0) {
        for(unsigned int i = 0; i < corecnt; i++) {
            CPU_SET(i, &bigcore_affinity_set);
            set_count++;
        }
    }

    printf("bigcore: selected %u performance/prime CPU cores (min=%lu, max=%lu kHz)\n", set_count, min_freq == ~0UL ? 0UL : min_freq, max_freq);
    has_affinity_set = true;
}

void make_big_core_affine() {
    if(big_core_affine) return;
    pthread_once(&s_affinity_once, create_affinity_set);
    int result = sched_setaffinity(0, sizeof(cpu_set_t), &bigcore_affinity_set);
    if(result != 0) {
        printf("bigcore: setting affinity failed: %s\n", strerror(errno));
    }else{
        printf("bigcore: forced current thread onto big core\n");
        big_core_affine = true;
    }
}

void make_all_cores_affine() {
    cpu_set_t all_cores;
    CPU_ZERO(&all_cores);
    long num_cores = sysconf(_SC_NPROCESSORS_CONF);
    if(num_cores <= 0) num_cores = 8;
    for(int i = 0; i < num_cores && i < MAX_CORES; i++) {
        CPU_SET(i, &all_cores);
    }
    sched_setaffinity(0, sizeof(cpu_set_t), &all_cores);
    big_core_affine = false;
    printf("bigcore: relaxed affinity to all cores for low-power operation\n");
}

__attribute__((visibility("default"))) JNIEXPORT void JNICALL
Java_git_artdeell_mojoexec_MojoExec_setUseBigCoreAffinity(JNIEnv *env, jclass clazz, jboolean useBigCore) {
    if(useBigCore == JNI_TRUE) {
        make_big_core_affine();
    } else {
        make_all_cores_affine();
    }
}
