idf_component_register(
    SRCS "voice_qa.c" "voice_network.c" "thought_store.c" "thought_backup.c" "thought_offline.c"
    INCLUDE_DIRS "."
    REQUIRES bsp bt esp_driver_usb_serial_jtag esp_hw_support esp_pm esp_timer esp_partition esp_rom nvs_flash esp_event esp_netif esp_wifi esp_websocket_client mbedtls
)
target_sources(${COMPONENT_LIB} PRIVATE
    "${CMAKE_CURRENT_LIST_DIR}/../assets/fonts/passport_menu_20.c"
    "${CMAKE_CURRENT_LIST_DIR}/../assets/fonts/passport_text_19.c"
    "${CMAKE_CURRENT_LIST_DIR}/../assets/fonts/passport_text_fallback_19.c"
)
