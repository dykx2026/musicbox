// 电脑端单测宿主：把 App 的纯逻辑模块原样拉进来（不含 JNI 层），
// 这样歌单/队列/JSON/音频效果这些逻辑可以在 PC 上用 cargo test 验证，不用装到手机。
// 注意：这里只是 #[path] 引用同一份源码，不复制，改 core/src 就自动生效。

#[path = "../../core/src/jsonlite.rs"]
pub mod jsonlite;

#[path = "../../core/src/model.rs"]
pub mod model;

#[path = "../../core/src/state.rs"]
pub mod state;

#[path = "../../core/src/fx.rs"]
pub mod fx;
