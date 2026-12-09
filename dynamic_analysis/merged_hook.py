import frida
import subprocess
import threading
import json
import os

def save_buffer_to_files(apk_dir_name, data_buffer):
    print("\n[*] Starting to save all buffered data to files...")
    for category, data_list in data_buffer.items():
        os.makedirs(apk_dir_name, exist_ok=True)
        output_file = f"{category}.json"
        file_path = f"{apk_dir_name}/{output_file}"

        with open(file_path, "w", encoding="utf-8") as f:
            json.dump(data_list, f, indent=2, ensure_ascii=False)
        
        if data_list:
            print(f"[+] Saved {len(data_list)} items to {output_file}")
        else:
            print(f"[*] Created empty file: {output_file}")

def hook_with_fastbot(
        package_name, 
        apk_dir_name,
        device_id,
        duration_minutes=3, 
        throttle_ms=500, 
    ):
    data_buffer = {
        "info_get": [], "info_trans": [], "thread": [], "native_info": []
    }
    buffer_lock = threading.Lock()

    print("[*] Initializing output files...")
    for category in data_buffer.keys():
        file_path = os.path.join(apk_dir_name, f"{category}.json")
        os.makedirs(os.path.dirname(file_path), exist_ok=True)
        with open(file_path, "w", encoding="utf-8") as f:
            json.dump([], f)
    
    session = None
    fastbot_proc = None

    base_dir = os.path.dirname(os.path.abspath(__file__))
    js_path = os.path.join(base_dir, "merged_hook.js")
    
    try:
        device = frida.get_usb_device()
        pid = device.spawn([package_name])
        session = device.attach(pid)

        with open(js_path, "r", encoding="utf-8") as f:
            script_code = f.read()
        script = session.create_script(script_code)

        stop_event = threading.Event()

        def on_message(message, data):
            nonlocal data_buffer
            if message.get("type") == "send":
                payload = message.get("payload", {})
                if payload.get("type") == "stack_trace":
                    category = payload.get("category")
                    batch_data = payload.get("data", [])
                    if category in data_buffer and batch_data:
                        with buffer_lock:
                            data_buffer[category].extend(batch_data)
                        print(f"[+] Buffered {len(batch_data)} new items for {category}", end='\r')
            elif message.get("type") == "error":
                print("\n[-] JavaScript Error:", message.get("description"))

        def on_detached(reason):
            print(f"\n[*] Frida session detached. Reason: {reason}. Triggering cleanup.")
            stop_event.set()

        session.on('detached', on_detached)
        script.on("message", on_message)
        script.load()
        device.resume(pid)
        print(f"[*] App resumed. Launching Fastbot for {duration_minutes} minutes...")

        fastbot_cmd = [
             "adb", "-s", device_id, "shell",
             "CLASSPATH=/sdcard/monkeyq.jar:/sdcard/framework.jar:/sdcard/fastbot-thirdpart.jar",
             "exec", "app_process", "/system/bin", "com.android.commands.monkey.Monkey",
             "-p", package_name, "--agent", "reuseq", "--running-minutes", str(duration_minutes),
             "--throttle", str(throttle_ms), "-v", "-v"
        ]
        fastbot_proc = subprocess.Popen(fastbot_cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        
        stop_event.wait(timeout=60 * duration_minutes + 10)

    except Exception as e:
        print(f"[-] An error occurred in the main thread: {e}")
        if "need Gadget to attach on jailed Android" in str(e):
            return False
    finally:
        print("\n[*] Test finished or was interrupted. Cleaning up...")

        if fastbot_proc and fastbot_proc.poll() is None:
            print("[*] Terminating Fastbot process...")
            try:
                subprocess.run(["adb", "-s", device_id, "shell", "pkill", "-f", "com.android.commands.monkey"], timeout=10, check=False)
                fastbot_proc.kill()
            except Exception as e:
                print(f"[-] Failed to kill Fastbot process: {e}")
        save_buffer_to_files(apk_dir_name, data_buffer)

        if session:
            print("[*] Detaching session...")
            session.detach()
        
        try:
            device = frida.get_usb_device()
            device.kill(package_name)
            print(f"[+] Successfully killed process: {package_name}")
        except Exception:
            pass
        
        print("[*] Cleanup complete.")
    return True


if __name__ == "__main__":
    # config
    package_name=""
    apk_dir_name = ""
    device_id=""
    
    hook_with_fastbot(
        package_name=package_name,
        apk_dir_name=apk_dir_name,
        device_id=device_id,
        duration_minutes=4,
        throttle_ms=300
    )
