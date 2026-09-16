plugins {
	alias(libs.plugins.android.library)
	alias(libs.plugins.metro)
	alias(libs.plugins.ksp)
	alias(libs.plugins.compose.compiler)
	id("android-module-dependencies")
	id("test-module-dependencies")
	id("jacoco-module-dependencies")
}

android {
	namespace = "app.aaps.pump.xindana"
	buildFeatures {
		dataBinding = true
	}
}

dependencies {
	implementation(project(":core:data"))
	implementation(project(":core:interfaces"))
	implementation(project(":core:keys"))
	implementation(project(":core:objects"))
	implementation(project(":core:ui"))
	implementation(project(":core:utils"))
	implementation(project(":pump:common"))

	implementation(libs.androidx.compose.ui.tooling.preview)
	debugImplementation(libs.androidx.compose.ui.tooling)

	testImplementation(project(":shared:tests"))
}
