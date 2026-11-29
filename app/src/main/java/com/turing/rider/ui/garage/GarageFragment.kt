package com.turing.rider.ui.garage

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.turing.rider.R
import com.turing.rider.data.MotorcycleEntity
import com.turing.rider.databinding.FragmentGarageBinding
import com.turing.rider.util.IdFormat
import kotlinx.coroutines.launch

class GarageFragment : Fragment(), MotorcycleAdapter.Listener {

    private var _binding: FragmentGarageBinding? = null
    private val binding get() = _binding!!

    private val viewModel: GarageViewModel by viewModels()
    private val adapter = MotorcycleAdapter(this)

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentGarageBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.rvMotorcycles.layoutManager = LinearLayoutManager(requireContext())
        binding.rvMotorcycles.adapter = adapter

        binding.fabAddBike.setOnClickListener {
            MotorcycleDialogs.showForm(requireContext(), layoutInflater, null) { bike ->
                viewModel.save(bike)
                toast(R.string.msg_bike_saved)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.motorcycles.collect { list ->
                    if (list == null) return@collect
                    adapter.submitList(list)
                    binding.cardEmptyState.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
                    binding.rvMotorcycles.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
                }
            }
        }
    }

    // --- MotorcycleAdapter.Listener ---

    override fun onUpdateOdometer(motorcycle: MotorcycleEntity) {
        MotorcycleDialogs.showUpdateOdometer(requireContext(), layoutInflater, motorcycle) { km ->
            viewModel.updateOdometer(motorcycle.id, km)
            toast(R.string.msg_odometer_updated)
        }
    }

    override fun onOilChanged(motorcycle: MotorcycleEntity) {
        confirm(
            R.string.confirm_oil_title,
            getString(R.string.confirm_oil_message, IdFormat.km(motorcycle.odometerKm)),
            R.string.confirm_log
        ) {
            viewModel.markOilChanged(motorcycle.id)
            toast(R.string.msg_oil_logged)
        }
    }

    override fun onAirFilterChanged(motorcycle: MotorcycleEntity) {
        confirm(
            R.string.confirm_filter_title,
            getString(R.string.confirm_filter_message, IdFormat.km(motorcycle.odometerKm)),
            R.string.confirm_log
        ) {
            viewModel.markAirFilterChanged(motorcycle.id)
            toast(R.string.msg_filter_logged)
        }
    }

    override fun onEdit(motorcycle: MotorcycleEntity) {
        MotorcycleDialogs.showForm(requireContext(), layoutInflater, motorcycle) { bike ->
            viewModel.save(bike)
            toast(R.string.msg_bike_saved)
        }
    }

    override fun onDelete(motorcycle: MotorcycleEntity) {
        confirm(
            R.string.confirm_delete_title,
            getString(
                R.string.confirm_delete_message,
                "${motorcycle.brand} ${motorcycle.model}",
                motorcycle.plate
            ),
            R.string.action_delete
        ) {
            viewModel.delete(motorcycle)
            toast(R.string.msg_bike_deleted)
        }
    }

    private fun confirm(
        @StringRes title: Int,
        message: String,
        @StringRes positive: Int,
        onConfirm: () -> Unit
    ) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(positive) { _, _ -> onConfirm() }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun toast(@StringRes res: Int) {
        Snackbar.make(binding.root, res, Snackbar.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        binding.rvMotorcycles.adapter = null
        super.onDestroyView()
        _binding = null
    }
}
