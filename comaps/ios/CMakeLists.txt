# Orbit's iOS bridge to CoMaps, added to the CoMaps tree by comaps/ios/build-ios.sh.
project(orbit_map_kit)

set(SRC
  OrbitMapKit.h
  OrbitMapKit.mm
  MetalContextFactory.h
  MetalContextFactory.mm
)

omim_add_library(${PROJECT_NAME} ${SRC})
target_compile_options(${PROJECT_NAME} PRIVATE -fobjc-arc)
target_link_libraries(${PROJECT_NAME} map)
