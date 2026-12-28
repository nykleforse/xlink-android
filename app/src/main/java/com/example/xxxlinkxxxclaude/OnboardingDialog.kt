package com.example.p2pcodec2

import android.app.Dialog
import android.content.Context
import android.os.Bundle
import android.view.Window
import android.view.WindowManager
import com.example.xxxlinkxxx.R
import com.example.xxxlinkxxx.databinding.DialogOnboardingBinding

internal class OnboardingDialog(
    context: Context,
    private val onFinished: () -> Unit
) : Dialog(context) {
    private lateinit var binding: DialogOnboardingBinding

    private val steps = listOf(
        Step(R.string.onboarding_step_welcome_title, R.string.onboarding_step_welcome_body),
        Step(R.string.onboarding_step_account_title, R.string.onboarding_step_account_body),
        Step(R.string.onboarding_step_contacts_title, R.string.onboarding_step_contacts_body),
        Step(R.string.onboarding_step_chat_title, R.string.onboarding_step_chat_body),
        Step(R.string.onboarding_step_security_title, R.string.onboarding_step_security_body)
    )
    private val flow = OnboardingFlow(steps.size)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        binding = DialogOnboardingBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setCancelable(false)
        setCanceledOnTouchOutside(false)

        binding.onboardingSkip.setOnClickListener { finishOnboarding() }
        binding.onboardingBack.setOnClickListener {
            if (flow.back()) {
                renderStep()
            }
        }
        binding.onboardingNext.setOnClickListener {
            if (flow.isLast) finishOnboarding()
            else if (flow.next()) {
                renderStep()
            }
        }
        renderStep()
    }

    override fun onStart() {
        super.onStart()
        window?.let {
            it.setBackgroundDrawableResource(android.R.color.transparent)
            it.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        }
    }

    private fun renderStep() {
        val current = steps[flow.page]
        binding.onboardingTitle.setText(current.title)
        binding.onboardingBody.setText(current.body)
        binding.onboardingProgress.text = context.getString(
            R.string.onboarding_progress, flow.page + 1, steps.size
        )
        binding.onboardingBack.isEnabled = !flow.isFirst
        binding.onboardingNext.setText(
            if (flow.isLast) R.string.onboarding_start
            else R.string.onboarding_next
        )
        binding.onboardingBack.alpha = if (flow.isFirst) 0.45f else 1f
    }

    private fun finishOnboarding() {
        OnboardingPreferences(context).markCompleted()
        dismiss()
        onFinished()
    }

    private data class Step(val title: Int, val body: Int)
}
