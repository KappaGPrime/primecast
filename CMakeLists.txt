cmake_minimum_required(VERSION 3.28...3.30)

include("${CMAKE_CURRENT_SOURCE_DIR}/cmake/common/bootstrap.cmake" NO_POLICY_SCOPE)

project(${_name} VERSION ${_version})

option(ENABLE_FRONTEND_API "Use obs-frontend-api for UI functionality" ON)
option(ENABLE_QT "Use Qt functionality" ON)

# Gli avvisi non bloccano la compilazione (restano visibili nel log)
set(CMAKE_COMPILE_WARNING_AS_ERROR OFF)

include(compilerconfig)
include(defaults)
include(helpers)

add_library(${CMAKE_PROJECT_NAME} MODULE)

find_package(libobs REQUIRED)
target_link_libraries(${CMAKE_PROJECT_NAME} PRIVATE OBS::libobs)

find_package(obs-frontend-api REQUIRED)
target_link_libraries(${CMAKE_PROJECT_NAME} PRIVATE OBS::obs-frontend-api)

find_package(Qt6 REQUIRED COMPONENTS Core Gui Widgets Network)
target_link_libraries(${CMAKE_PROJECT_NAME} PRIVATE Qt6::Core Qt6::Gui Qt6::Widgets Qt6::Network)
target_compile_options(
  ${CMAKE_PROJECT_NAME}
  PRIVATE $<$<C_COMPILER_ID:Clang,AppleClang>:-Wno-quoted-include-in-framework-header -Wno-comma>
)
set_target_properties(${CMAKE_PROJECT_NAME} PROPERTIES AUTOMOC ON AUTOUIC ON AUTORCC ON)

# Aggiornamenti: commit compilato e canale («prova» dai rami di lavoro, «ultima» da main)
if("$ENV{GITHUB_REF_NAME}" STREQUAL "main")
  set(PB_CHANNEL "ultima")
else()
  set(PB_CHANNEL "prova")
endif()
target_compile_definitions(${CMAKE_PROJECT_NAME} PRIVATE PB_COMMIT="$ENV{GITHUB_SHA}" PB_CHANNEL="${PB_CHANNEL}")

if(OS_WINDOWS)
  target_link_libraries(${CMAKE_PROJECT_NAME} PRIVATE winhttp crypt32 ws2_32 bcrypt mfplat mfuuid ole32 oleaut32 uiautomationcore winmm pdh dxgi)
  # Discord: amici in chiamata nei riquadri fissi (accessibilità di Windows + cattura finestra)
  target_sources(
    ${CMAKE_PROJECT_NAME}
    PRIVATE src/discord.hpp src/discord_tracker.hpp src/discord_tracker.cpp src/discord_source.cpp src/discord_panel.cpp src/discord_grid.cpp
  )
  target_compile_definitions(${CMAKE_PROJECT_NAME} PRIVATE UNICODE _UNICODE NOMINMAX WIN32_LEAN_AND_MEAN)

  # Telefono in SRT (rete IRL): FFmpeg con SRT è già dentro OBS (avformat/avcodec/avutil di obs-deps).
  # Caricate solo al primo uso (DELAYLOAD): se una versione di OBS non le avesse, il plugin parte lo stesso.
  find_path(PB_FFMPEG_INCLUDE libavformat/avformat.h REQUIRED)
  find_library(PB_AVFORMAT_LIB avformat REQUIRED)
  find_library(PB_AVCODEC_LIB avcodec REQUIRED)
  find_library(PB_AVUTIL_LIB avutil REQUIRED)
  target_include_directories(${CMAKE_PROJECT_NAME} PRIVATE "${PB_FFMPEG_INCLUDE}")
  target_link_libraries(
    ${CMAKE_PROJECT_NAME}
    PRIVATE "${PB_AVFORMAT_LIB}" "${PB_AVCODEC_LIB}" "${PB_AVUTIL_LIB}" delayimp
  )
  target_link_options(
    ${CMAKE_PROJECT_NAME}
    PRIVATE /DELAYLOAD:avformat-61.dll /DELAYLOAD:avcodec-61.dll /DELAYLOAD:avutil-59.dll
  )
endif()

target_sources(
  ${CMAKE_PROJECT_NAME}
  PRIVATE
    src/plugin-main.cpp
    src/http.cpp
    src/http.hpp
    src/auth.cpp
    src/auth.hpp
    src/cloud.cpp
    src/cloud.hpp
    src/collections.cpp
    src/collections.hpp
    src/dock.cpp
    src/dock.hpp
    src/phone_source.cpp
    src/phone_source.hpp
    src/phone_receiver.cpp
    src/phone_receiver.hpp
    src/phone_sync.cpp
    src/phone_sync.hpp
    src/pc_sync.cpp
    src/pc_sync.hpp
    src/thirdparty/qrcodegen.cpp
    src/thirdparty/qrcodegen.hpp
    src/media_tools.cpp
    src/media_tools.hpp
    src/regia.cpp
    src/handoff.cpp
    src/registi.cpp
    src/help.cpp
    src/vod.cpp
    src/vod_cloud.cpp
    src/scene_drive.cpp
    src/marathon.cpp
    src/reports.cpp
    src/extras.cpp
    src/precheck.cpp
    src/replay.cpp
    src/intercom.cpp
    src/switches.cpp
    src/switches.hpp
    src/extras.hpp
    src/reports.hpp
    src/marathon.hpp
    src/vod_cloud.hpp
    src/scene_drive.hpp
    src/scroll_hint.cpp
    src/scroll_hint.hpp
    src/vod.hpp
    src/missing_files.cpp
    src/missing_files.hpp
    src/help.hpp
    src/registi.hpp
    src/handoff.hpp
    src/claude_dock.cpp
    src/claude_dock.hpp
    src/regia.hpp
    src/assistant.cpp
    src/assistant.hpp
    src/twitch.cpp
    src/twitch.hpp
    src/voice.cpp
    src/voice.hpp
    src/twitch_web.cpp
    src/twitch_web.hpp
    src/micdevice.cpp
    src/micdevice.hpp
    src/websocket.hpp
    src/feed.cpp
    src/feed.hpp
    src/feed_dock.cpp
    src/feed_dock.hpp
    src/i18n.cpp src/linked.cpp src/multistream.cpp src/updater.cpp src/chat_dock.cpp
    src/chat_dock.hpp
    src/setup_wizard.cpp
    src/setup_wizard.hpp
    src/config.hpp
)

set_target_properties_plugin(${CMAKE_PROJECT_NAME} PROPERTIES OUTPUT_NAME ${_name})
