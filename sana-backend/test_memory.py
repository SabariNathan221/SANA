from memory import (
    initialize_memory,
    save_memory,
    get_memory,
    get_all_memories,
    delete_memory,
    build_memory_context
)

initialize_memory()

print("\n--- MEMORY SAVING TEST ---")

save_memory("test", "test_name", "Sabari")
save_memory("test", "test_language", "Tanglish")
save_memory("test", "test_goal", "Java Placement Preparation")

print("Memories saved successfully")

print("\n--- MEMORY RETRIEVAL TEST ---")

print("Name:", get_memory("test_name"))
print("Language:", get_memory("test_language"))
print("Goal:", get_memory("test_goal"))

print("\n--- MEMORY UPDATE TEST ---")

save_memory("test", "test_language", "Tamil and English")

print("Updated Language:", get_memory("test_language"))

print("\n--- ALL MEMORIES ---")

for memory in get_all_memories():
    print(memory["memory_key"], ":", memory["memory_value"])

print("\n--- AI MEMORY CONTEXT ---")

print(build_memory_context())

print("\n--- MEMORY DELETION TEST ---")

delete_memory("test_goal")

print("Deleted Memory:", get_memory("test_goal"))

print("\n--- CLEANUP ---")

delete_memory("test_name")
delete_memory("test_language")

print("Test memories removed")
print("SANA Memory Testing Completed")